package com.shiftwork.connection;

import com.shiftwork.adapter.cli.CliAgentAdapter;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.cli.CliLoginHandle;
import com.shiftwork.adapter.cli.CliLoginListener;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Unified login-attempt lifecycle manager for all local CLI subscriptions
 * ({@link CliKind#CODEX}, {@link CliKind#CLAUDE}, {@link CliKind#ANTIGRAVITY}).
 */
@Service
public class LocalCliSubscriptionService {

	public enum AttemptStatus { STARTING, SIGN_IN_REQUIRED, READY, FAILED, EXPIRED }

	public record AttemptView(
		UUID attemptId,
		AttemptStatus status,
		String authorizeUrl,
		boolean awaitingCode,
		Instant expiresAt,
		String errorMessage
	) {}

	public record DeviceAttemptView(
		UUID attemptId,
		AttemptStatus status,
		String verificationUrl,
		String userCode,
		Instant expiresAt,
		String errorMessage
	) {}

	private static final class LoginAttempt {
		final UUID id;
		final CliKind kind;
		final UUID ownerUserId;
		final UUID connectionId;
		final Path homeDir;
		final Instant expiresAt;
		volatile AttemptStatus status = AttemptStatus.STARTING;
		volatile String authorizeUrl;
		volatile String userCode;
		volatile String errorMessage;
		volatile CliLoginHandle handle;
		final CountDownLatch completedLatch = new CountDownLatch(1);

		LoginAttempt(UUID id, CliKind kind, UUID ownerUserId, UUID connectionId, Path homeDir, Instant expiresAt) {
			this.id = id;
			this.kind = kind;
			this.ownerUserId = ownerUserId;
			this.connectionId = connectionId;
			this.homeDir = homeDir;
			this.expiresAt = expiresAt;
		}

		AttemptStatus effectiveStatus() {
			AttemptStatus current = status;
			if ((current == AttemptStatus.STARTING || current == AttemptStatus.SIGN_IN_REQUIRED)
				&& Instant.now().isAfter(expiresAt)) {
				return AttemptStatus.EXPIRED;
			}
			return current;
		}

		AttemptView toAttemptView() {
			AttemptStatus current = effectiveStatus();
			return new AttemptView(id, current, authorizeUrl, current == AttemptStatus.SIGN_IN_REQUIRED,
				expiresAt, errorMessage);
		}

		DeviceAttemptView toDeviceView() {
			return new DeviceAttemptView(id, effectiveStatus(), authorizeUrl, userCode, expiresAt, errorMessage);
		}
	}

	private final LocalCliCredentialStore store;
	private final ConnectionService connections;
	private final ConcurrentHashMap<UUID, LoginAttempt> attempts = new ConcurrentHashMap<>();

	public LocalCliSubscriptionService(LocalCliCredentialStore store, ConnectionService connections) {
		this.store = store;
		this.connections = connections;
	}

	public DeviceAttemptView startCodexAttempt(AuthenticatedUser user) {
		return startInternal(user, CliKind.CODEX).toDeviceView();
	}

	public DeviceAttemptView getCodexAttempt(AuthenticatedUser user, UUID attemptId) {
		return getInternal(user, CliKind.CODEX, attemptId).toDeviceView();
	}

	public ConnectionSummary completeCodexAttempt(AuthenticatedUser user, UUID attemptId, String label, boolean isDefault) {
		LoginAttempt attempt = getInternal(user, CliKind.CODEX, attemptId);
		if (attempt.effectiveStatus() != AttemptStatus.READY) {
			throw ApiException.conflict("CHATGPT_SIGN_IN_NOT_READY",
				"Complete ChatGPT sign-in before saving this connection.");
		}
		UUID connectionId = UUID.randomUUID();
		store.installCodexCredentials(connectionId, attempt.homeDir);
		String cleanLabel = TextUtils.defaultIfBlank(label, CliKind.CODEX.defaultLabel());
		try {
			ConnectionSummary saved = connections.createLocalCliConnection(
				user, connectionId, CliKind.CODEX, cleanLabel, isDefault);
			attempts.remove(attemptId);
			ProcessUtils.deleteRecursively(attempt.homeDir);
			return saved;
		} catch (RuntimeException ex) {
			store.deleteConnectionCredentials(CliKind.CODEX, connectionId);
			throw ex;
		}
	}

	public void cancelCodexAttempt(AuthenticatedUser user, UUID attemptId) {
		cancelAttempt(user, CliKind.CODEX, attemptId);
	}

	public AttemptView startAttempt(AuthenticatedUser user, CliKind kind) {
		return startInternal(user, kind).toAttemptView();
	}

	public AttemptView submitCode(AuthenticatedUser user, CliKind kind, UUID attemptId, String code) {
		LoginAttempt attempt = requireOwnedAttempt(user, kind, attemptId);
		if (TextUtils.isBlank(code)) {
			throw ApiException.invalid("INVALID_AUTH_CODE", "Paste the authorization code from the sign-in page.");
		}
		if (attempt.status == AttemptStatus.READY) {
			return attempt.toAttemptView();
		}
		if (attempt.status == AttemptStatus.FAILED || attempt.status == AttemptStatus.EXPIRED) {
			throw ApiException.conflict("SIGN_IN_NOT_ACTIVE", "This sign-in attempt has ended. Start a new one.");
		}
		if (attempt.handle != null) {
			attempt.handle.submitCode(code);
		}
		try {
			attempt.completedLatch.await(5, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		return attempt.toAttemptView();
	}

	public AttemptView getAttempt(AuthenticatedUser user, CliKind kind, UUID attemptId) {
		return getInternal(user, kind, attemptId).toAttemptView();
	}

	public ConnectionSummary completeAttempt(AuthenticatedUser user, CliKind kind, UUID attemptId,
		String label, boolean isDefault) {
		if (kind == CliKind.CODEX) {
			return completeCodexAttempt(user, attemptId, label, isDefault);
		}
		LoginAttempt attempt = getInternal(user, kind, attemptId);
		if (attempt.effectiveStatus() != AttemptStatus.READY) {
			throw ApiException.conflict("SIGN_IN_NOT_READY",
				"Complete " + kind.displayName() + " sign-in before saving this connection.");
		}
		String cleanLabel = TextUtils.defaultIfBlank(label, kind.defaultLabel());
		try {
			ConnectionSummary saved = connections.createLocalCliConnection(
				user, attempt.connectionId, kind, cleanLabel, isDefault);
			attempts.remove(attemptId);
			return saved;
		} catch (RuntimeException ex) {
			store.deleteConnectionCredentials(kind, attempt.connectionId);
			throw ex;
		}
	}

	public void cancelAttempt(AuthenticatedUser user, CliKind kind, UUID attemptId) {
		LoginAttempt attempt = requireOwnedAttempt(user, kind, attemptId);
		attempts.remove(attemptId);
		if (attempt.handle != null) attempt.handle.cancel();
		ProcessUtils.deleteRecursively(attempt.homeDir);
	}

	private LoginAttempt startInternal(AuthenticatedUser user, CliKind kind) {
		if (!store.isAvailable(kind)) {
			String code = kind == CliKind.CODEX ? "LOCAL_CHATGPT_UNAVAILABLE" : "LOCAL_CLI_UNAVAILABLE";
			String msg = kind == CliKind.CODEX
				? "Local ChatGPT sign-in is disabled on this server."
				: "Local subscription sign-in is disabled on this server.";
			throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, msg);
		}
		CliAgentAdapter adapter = store.adapter(kind).orElse(null);
		if (adapter == null || !adapter.isCliAvailable()) {
			String code = kind == CliKind.CODEX ? "CODEX_CLI_UNAVAILABLE" : kind.name() + "_CLI_UNAVAILABLE";
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, code,
				"Install the " + kind.displayName() + " CLI on this machine to connect locally.");
		}
		if (!adapter.isPythonAvailable()) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "PYTHON_UNAVAILABLE",
				"Python 3 is required on this machine for local " + kind.displayName() + " sign-in.");
		}

		cleanupExpiredAttempts();
		UUID userId = connections.resolveUserId(user);
		UUID attemptId = UUID.randomUUID();
		UUID connectionId = UUID.randomUUID();
		Path home = kind == CliKind.CODEX
			? store.prepareAttemptHome(kind, attemptId)
			: store.prepareConnectionHome(kind, connectionId);
		var attempt = new LoginAttempt(attemptId, kind, userId, connectionId, home, Instant.now().plusSeconds(600));
		attempts.put(attemptId, attempt);

		var promptReady = new CountDownLatch(1);
		attempt.handle = adapter.startLogin(home, new CliLoginListener() {
			@Override
			public void onAuthorizeUrl(String authorizeUrl) {
				attempt.authorizeUrl = authorizeUrl;
				if (attempt.status == AttemptStatus.STARTING) {
					attempt.status = AttemptStatus.SIGN_IN_REQUIRED;
				}
				promptReady.countDown();
			}

			@Override
			public void onDeviceVerificationPrompt(String verificationUrl, String userCode) {
				attempt.authorizeUrl = verificationUrl;
				attempt.userCode = userCode;
				if (attempt.status == AttemptStatus.STARTING) {
					attempt.status = AttemptStatus.SIGN_IN_REQUIRED;
				}
				promptReady.countDown();
			}

			@Override
			public void onCompleted(boolean succeeded, String errorMessage) {
				if (succeeded) {
					attempt.status = AttemptStatus.READY;
					attempt.errorMessage = null;
				} else if (attempt.status != AttemptStatus.EXPIRED) {
					attempt.status = AttemptStatus.FAILED;
					attempt.errorMessage = errorMessage;
				}
				promptReady.countDown();
				attempt.completedLatch.countDown();
			}
		});

		try {
			promptReady.await(5, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		return attempt;
	}

	private LoginAttempt getInternal(AuthenticatedUser user, CliKind kind, UUID attemptId) {
		LoginAttempt attempt = requireOwnedAttempt(user, kind, attemptId);
		if ((attempt.status == AttemptStatus.STARTING || attempt.status == AttemptStatus.SIGN_IN_REQUIRED)
			&& Instant.now().isAfter(attempt.expiresAt)) {
			attempt.status = AttemptStatus.EXPIRED;
			if (attempt.handle != null) attempt.handle.cancel();
			if (kind != CliKind.CODEX) {
				ProcessUtils.deleteRecursively(attempt.homeDir);
			}
		}
		return attempt;
	}

	private LoginAttempt requireOwnedAttempt(AuthenticatedUser user, CliKind kind, UUID attemptId) {
		UUID userId = kind == CliKind.CODEX
			? connections.findUserId(user).orElseThrow(ApiException::notFound)
			: connections.resolveUserId(user);
		LoginAttempt attempt = attempts.get(attemptId);
		if (attempt == null || attempt.kind != kind || !userId.equals(attempt.ownerUserId)) {
			throw ApiException.notFound();
		}
		return attempt;
	}

	private void cleanupExpiredAttempts() {
		Instant now = Instant.now();
		attempts.values().removeIf(attempt -> {
			Instant cutoff = attempt.kind == CliKind.CODEX
				? attempt.expiresAt.plusSeconds(60)
				: attempt.expiresAt;
			if (now.isBefore(cutoff)) return false;
			if (attempt.handle != null) attempt.handle.cancel();
			ProcessUtils.deleteRecursively(attempt.homeDir);
			return true;
		});
	}
}
