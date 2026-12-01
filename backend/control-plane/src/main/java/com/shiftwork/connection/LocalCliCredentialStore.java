package com.shiftwork.connection;

import com.shiftwork.adapter.cli.CliAdapterRegistry;
import com.shiftwork.adapter.cli.CliAgentAdapter;
import com.shiftwork.adapter.cli.CliExecOutcome;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.api.ApiException;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunnerProtocol;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Unified local filesystem credential store and execution gateway for all {@link CliKind}s
 * ({@code CODEX}, {@code CLAUDE}, {@code ANTIGRAVITY}).
 */
@Component
public class LocalCliCredentialStore {

	private final ChatGptAuthProperties properties;
	private final CliAdapterRegistry cliAdapters;

	public LocalCliCredentialStore(ChatGptAuthProperties properties, CliAdapterRegistry cliAdapters) {
		this.properties = properties;
		this.cliAdapters = cliAdapters;
	}

	public boolean isAvailable(CliKind kind) {
		if (kind == null) return false;
		return kind == CliKind.CODEX
			? properties.isLocalChatGptAvailable()
			: properties.isLocalCliAvailable();
	}

	public boolean isCliInstalled(CliKind kind) {
		return adapter(kind)
			.map(a -> a.isCliAvailable() && (kind != CliKind.CODEX || a.isPythonAvailable()))
			.orElse(false);
	}

	public boolean isPythonAvailable(CliKind kind) {
		return adapter(kind).map(CliAgentAdapter::isPythonAvailable).orElse(false);
	}

	public boolean isConnectionReady(CliKind kind, UUID connectionId) {
		if (!isAvailable(kind) || connectionId == null) return false;
		Path dir = connectionDir(kind, connectionId);
		if (kind == CliKind.CODEX && !Files.isRegularFile(dir.resolve("auth.json"))) {
			return false;
		}
		return adapter(kind).map(a -> a.isSignedIn(dir)).orElse(false);
	}

	public void installCodexCredentials(UUID connectionId, Path attemptDir) {
		assertLocalModeEnabled(CliKind.CODEX);
		Path target = connectionDir(CliKind.CODEX, connectionId);
		try {
			prepareHome(CliKind.CODEX, target);
			Path sourceAuth = attemptDir.resolve("auth.json");
			if (!Files.isRegularFile(sourceAuth)) {
				throw new ApiException(HttpStatus.CONFLICT, "CHATGPT_SIGN_IN_NOT_READY",
					"ChatGPT credentials were not found. Try signing in again.");
			}
			Path targetAuth = target.resolve("auth.json");
			Files.copy(sourceAuth, targetAuth, StandardCopyOption.REPLACE_EXISTING);
			ProcessUtils.setOwnerOnlyPermissions(targetAuth, false);
		} catch (IOException ex) {
			ProcessUtils.deleteRecursively(target);
			throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "CREDENTIAL_STORAGE_FAILED",
				"Could not store local ChatGPT credentials on this device.");
		}
	}

	public void deleteConnectionCredentials(CliKind kind, UUID connectionId) {
		if (kind != null && connectionId != null) {
			ProcessUtils.deleteRecursively(connectionDir(kind, connectionId));
		}
	}

	public CliExecOutcome executeRun(CliKind kind, UUID connectionId, RunnerProtocol.RunPayload payload,
		BooleanSupplier cancelRequested, Consumer<String> lineSink) {
		return executeRun(kind, connectionId, null, payload, cancelRequested, lineSink);
	}

	public CliExecOutcome executeRun(CliKind kind, UUID connectionId, Path workingDirectory,
		RunnerProtocol.RunPayload payload, BooleanSupplier cancelRequested, Consumer<String> lineSink) {
		if (!isAvailable(kind)) {
			return CliExecOutcome.failed(RunFailureKind.CAPABILITY_UNSUPPORTED,
				"Local " + kind.displayName() + " execution is disabled on this server.");
		}
		CliAgentAdapter adapter = adapter(kind).orElse(null);
		if (adapter == null) {
			return CliExecOutcome.failed(RunFailureKind.CAPABILITY_UNSUPPORTED,
				"No local CLI adapter registered for " + kind.displayName() + ".");
		}
		return adapter.execute(connectionDir(kind, connectionId), workingDirectory, payload, cancelRequested, lineSink);
	}

	public Path prepareAttemptHome(CliKind kind, UUID attemptId) {
		assertLocalModeEnabled(kind);
		Path dir = attemptDir(kind, attemptId);
		prepareHome(kind, dir);
		return dir;
	}

	public Path prepareConnectionHome(CliKind kind, UUID connectionId) {
		assertLocalModeEnabled(kind);
		Path dir = connectionDir(kind, connectionId);
		prepareHome(kind, dir);
		return dir;
	}

	private void assertLocalModeEnabled(CliKind kind) {
		if (!isAvailable(kind)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "LOCAL_CREDENTIAL_MODE_DISABLED",
				"Plaintext local-host " + (kind == null ? "CLI" : kind.displayName())
					+ " credential mode is disabled outside local development.");
		}
	}

	public Path connectionDir(CliKind kind, UUID connectionId) {
		return Path.of(properties.storageDir(), kind.storageFolder(), "connections", connectionId.toString());
	}

	public Path attemptDir(CliKind kind, UUID attemptId) {
		return Path.of(properties.storageDir(), kind.storageFolder(), "attempts", attemptId.toString());
	}

	public java.util.Optional<CliAgentAdapter> adapter(CliKind kind) {
		return cliAdapters.get(kind);
	}

	private void prepareHome(CliKind kind, Path dir) {
		assertLocalModeEnabled(kind);
		try {
			Files.createDirectories(dir);
			ProcessUtils.setOwnerOnlyPermissions(dir, true);
			if (kind == CliKind.CODEX) {
				Path config = dir.resolve("config.toml");
				Files.writeString(config, "cli_auth_credentials_store = \"file\"\n");
				ProcessUtils.setOwnerOnlyPermissions(config, false);
			}
		} catch (IOException ex) {
			throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "CREDENTIAL_STORAGE_FAILED",
				"Could not prepare local " + kind.displayName() + " directory.");
		}
	}
}
