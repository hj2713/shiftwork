package com.shiftwork.connection;

import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ConnectionRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import com.shiftwork.security.SecretVaultService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConnectionService {
	private final ConnectionRepository connections;
	private final CurrentUserService users;
	private final CompanyService companies;
	private final SecretVaultService vault;
	private final ChatGptAuthProperties authProperties;
	private final LocalCliCredentialStore localCli;
	private final boolean serverApiKeyEnabled;

	@Autowired
	public ConnectionService(ConnectionRepository connections, CurrentUserService users, CompanyService companies,
		SecretVaultService vault, ChatGptAuthProperties authProperties, LocalCliCredentialStore localCli,
		@Value("${shiftwork.server-api-key.enabled:true}") boolean serverApiKeyEnabled) {
		this.connections = connections;
		this.users = users;
		this.companies = companies;
		this.vault = vault;
		this.authProperties = authProperties;
		this.localCli = localCli;
		this.serverApiKeyEnabled = serverApiKeyEnabled;
	}

	public ConnectionService(ConnectionRepository connections, CurrentUserService users, CompanyService companies,
		SecretVaultService vault, ChatGptAuthProperties authProperties, LocalCliCredentialStore localCli) {
		this(connections, users, companies, vault, authProperties, localCli, true);
	}

	public record Capabilities(
		boolean localChatGptLoginAvailable,
		boolean localCodexCliAvailable,
		boolean cloudChatGptOAuthAvailable,
		boolean localClaudeLoginAvailable,
		boolean localClaudeCliAvailable,
		boolean localAntigravityLoginAvailable,
		boolean localAntigravityCliAvailable,
		List<com.shiftwork.domain.AcpModels.RuntimeEngineDescriptor> engines
	) {
		public Capabilities(boolean localChatGptLoginAvailable, boolean localCodexCliAvailable,
			boolean cloudChatGptOAuthAvailable) {
			this(localChatGptLoginAvailable, localCodexCliAvailable, cloudChatGptOAuthAvailable,
				false, false, false, false, List.of());
		}

		public Capabilities(boolean localChatGptLoginAvailable, boolean localCodexCliAvailable,
			boolean cloudChatGptOAuthAvailable, boolean localClaudeLoginAvailable, boolean localClaudeCliAvailable,
			boolean localAntigravityLoginAvailable, boolean localAntigravityCliAvailable) {
			this(localChatGptLoginAvailable, localCodexCliAvailable, cloudChatGptOAuthAvailable,
				localClaudeLoginAvailable, localClaudeCliAvailable, localAntigravityLoginAvailable,
				localAntigravityCliAvailable, List.of());
		}
	}

	public Capabilities capabilities() {
		boolean localCliAvailable = authProperties.isLocalCliAvailable();
		return new Capabilities(
			authProperties.isLocalChatGptAvailable(),
			localCli.isCliInstalled(CliKind.CODEX),
			authProperties.isCloudSiwcConfigured(),
			localCliAvailable,
			localCli.isCliInstalled(CliKind.CLAUDE),
			localCliAvailable,
			localCli.isCliInstalled(CliKind.ANTIGRAVITY),
			runtimeEngines());
	}

	public List<com.shiftwork.domain.AcpModels.RuntimeEngineDescriptor> runtimeEngines() {
		return com.shiftwork.adapter.acp.AcpEngineRegistry.catalog();
	}

	public boolean isCloudSiwcAvailable() {
		return authProperties.isCloudSiwcConfigured();
	}

	public boolean isServerApiKeyAvailable() {
		return serverApiKeyEnabled && vault.configured();
	}

	public String resolveServerApiKeySecret(UUID connectionId) {
		var record = connections.lockOAuthConnection(connectionId).orElseThrow(ApiException::notFound);
		if (record.authKind() != ConnectionAuthKind.SERVER_API_KEY) {
			throw ApiException.invalid("UNSUPPORTED_CONNECTION_MODE", "Connection is not a server API key.");
		}
		if (record.health() == ConnectionHealth.DISABLED) {
			throw ApiException.conflict("CONNECTION_DISABLED", "This connection is disabled.");
		}
		if (record.health() == ConnectionHealth.NEEDS_REAUTH) {
			throw ApiException.conflict("AUTH_EXPIRED", "API key needs to be updated.");
		}
		UUID principal = record.companyId() == null ? record.ownerUserId() : record.companyId();
		return vault.decrypt(connectionId, record.scope(), principal,
			new SecretVaultService.SealedSecret(record.encryptedSecret(), record.secretIv()));
	}

	UUID resolveUserId(AuthenticatedUser user) {
		return users.resolveOrCreateUserId(user);
	}

	void requireCompanyReadAccess(AuthenticatedUser user, UUID companyId) {
		companies.requireOwner(user, companyId);
	}

	Optional<UUID> findUserId(AuthenticatedUser user) {
		return users.findUserId(user);
	}

	List<ConnectionSummary> list(AuthenticatedUser user, UUID companyId) {
		if (companyId != null) return connections.list(companies.requireOwner(user, companyId), companyId);
		return users.findUserId(user).map(owner -> connections.list(owner, null)).orElseGet(List::of);
	}

	@Transactional
	ConnectionSummary create(AuthenticatedUser user, UUID companyId, ConnectionController.Create input) {
		UUID owner = companyId == null ? users.resolveOrCreateUserId(user) : companies.requireOwner(user, companyId);
		var scope = companyId == null ? ConnectionScope.USER_PERSONAL : ConnectionScope.COMPANY_SHARED_ORG_API;
		if (companyId != null && (input.authKind() != ConnectionAuthKind.SERVER_API_KEY || input.scope() == ConnectionScope.USER_PERSONAL)) {
			throw ApiException.invalid("PERSONAL_SUBSCRIPTION_NOT_ALLOWED_IN_SHARED_POOL", "Shared connections require a company API key");
		}
		if (input.scope() != null && input.scope() != scope || input.departmentId() != null || input.baseUrl() != null
			|| input.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH) {
			throw ApiException.invalid("UNSUPPORTED_CONNECTION_MODE", "This connection mode is unavailable");
		}
		try {
			RuntimeCapabilities.forMode(input.provider(), input.authKind());
		} catch (IllegalArgumentException ex) {
			throw ApiException.invalid("UNSUPPORTED_CONNECTION_MODE", "Unsupported provider and credential combination");
		}
		boolean local = input.authKind() == ConnectionAuthKind.LOCAL_API_KEY || input.authKind().isLocalCliSubscription();
		if (input.authKind() == ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION
			&& input.runnerId() == null && !authProperties.isLocalChatGptAvailable()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "LOCAL_CREDENTIAL_MODE_DISABLED",
				"Plaintext local-host Codex mode is disabled outside local development.");
		}
		if ((input.authKind() == ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION
			|| input.authKind() == ConnectionAuthKind.LOCAL_ANTIGRAVITY_SUBSCRIPTION)
			&& input.runnerId() == null) {
			throw ApiException.invalid("UNSUPPORTED_CONNECTION_MODE", "Sign in directly or pair a local runner to connect this subscription");
		}
		if (input.runnerId() != null && (!local || !connections.ownsRunner(input.runnerId(), owner, companyId))) {
			throw ApiException.invalid("INVALID_RUNNER_BINDING", "Runner unavailable for this connection");
		}
		UUID id = UUID.randomUUID();
		var key = protect(id, scope, companyId == null ? owner : companyId, input.authKind(), input.secretValue());
		connections.insert(new ConnectionRepository.NewConnection(id, owner, companyId, scope, input.label().strip(),
			input.provider(), input.authKind(), input.runnerId(), input.defaultModel(), Boolean.TRUE.equals(input.isDefault()), key));
		return connections.findAccessible(owner, id).orElseThrow(ApiException::notFound);
	}

	@Transactional
	ConnectionSummary createLocalCliConnection(AuthenticatedUser user, UUID connectionId, CliKind kind,
		String label, boolean isDefault) {
		UUID owner = users.resolveOrCreateUserId(user);
		connections.insert(new ConnectionRepository.NewConnection(connectionId, owner, null, ConnectionScope.USER_PERSONAL,
			label.strip(), kind.provider(), kind.authKind(), null, null, isDefault, null),
			ConnectionHealth.HEALTHY, kind.connectedMessage());
		return connections.findAccessible(owner, connectionId).orElseThrow(ApiException::notFound);
	}

	void saveOAuthState(UUID id, UUID userId, UUID companyId, String label, boolean isDefault, String returnOrigin,
		String stateHash, byte[] verifierEncrypted, byte[] verifierIv, Instant expiresAt, UUID reconnectConnectionId) {
		connections.insertOAuthState(id, userId, companyId, label, isDefault, returnOrigin, stateHash,
			verifierEncrypted, verifierIv, expiresAt, reconnectConnectionId);
	}

	Optional<ConnectionRepository.OAuthStateRecord> consumeOAuthState(String stateHash) {
		return connections.consumeOAuthState(stateHash);
	}

	void saveCloudOAuthConnection(UUID connectionId, UUID userId, String label, boolean isDefault,
		ConnectionRepository.ProtectedKey key, Instant accessExpiresAt, Instant refreshRotatedAt) {
		connections.insertCloudOAuth(new ConnectionRepository.NewConnection(connectionId, userId, null,
			ConnectionScope.USER_PERSONAL, label, ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH,
			null, null, isDefault, key), accessExpiresAt, refreshRotatedAt, null);
	}

	boolean reconnectCloudOAuthConnection(UUID connectionId, UUID ownerUserId, ConnectionRepository.ProtectedKey key,
		Instant accessExpiresAt, Instant refreshRotatedAt) {
		return connections.reconnectCloudOAuth(connectionId, ownerUserId, key, accessExpiresAt, refreshRotatedAt);
	}

	Optional<ConnectionRepository.OAuthTokenRecord> lockOAuthConnection(UUID connectionId) {
		return connections.lockOAuthConnection(connectionId);
	}

	void updateOAuthTokens(UUID connectionId, ConnectionRepository.ProtectedKey key, Instant accessExpiresAt,
		Instant refreshRotatedAt) {
		connections.updateOAuthTokens(connectionId, key, accessExpiresAt, refreshRotatedAt);
	}

	boolean updateOAuthTokensIfGeneration(UUID connectionId, long expectedGeneration,
		ConnectionRepository.ProtectedKey key, Instant accessExpiresAt, Instant refreshRotatedAt) {
		return connections.updateOAuthTokensIfGeneration(connectionId, expectedGeneration, key, accessExpiresAt, refreshRotatedAt);
	}

	public void markOAuthFailure(UUID connectionId, ConnectionHealth health, RunFailureKind failureKind, String message) {
		connections.updateHealth(connectionId, health, failureKind, message, null);
	}

	private ConnectionRepository.ProtectedKey protect(UUID id, ConnectionScope scope, UUID principal,
		ConnectionAuthKind kind, String secret) {
		if (kind != ConnectionAuthKind.SERVER_API_KEY) {
			if (secret != null) throw ApiException.invalid("SECRET_NOT_ALLOWED", "This mode keeps credentials on device");
			return null;
		}
		if (secret == null || secret.isBlank() || secret.length() <= 4 || secret.chars().anyMatch(Character::isISOControl)) {
			throw ApiException.invalid("INVALID_API_KEY", "A valid server API key is required");
		}
		if (!vault.configured()) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "VAULT_UNAVAILABLE", "Server key storage is unavailable");
		var sealed = vault.encrypt(id, scope, principal, secret);
		return new ConnectionRepository.ProtectedKey(sealed.ciphertext(), sealed.iv(), secret.substring(secret.length() - 4));
	}

	ConnectionSummary require(AuthenticatedUser user, UUID companyId, UUID id, boolean personalOnly) {
		return users.findUserId(user).flatMap(owner -> connections.findAccessible(owner, id))
			.filter(c -> companyId == null || companyId.equals(c.companyId()))
			.filter(c -> !personalOnly || c.scope() == ConnectionScope.USER_PERSONAL).orElseThrow(ApiException::notFound);
	}

	@Transactional
	ConnectionSummary update(AuthenticatedUser user, UUID companyId, UUID id, ConnectionController.Update input) {
		var c = require(user, companyId, id, false);
		if (input.label() != null && input.label().isBlank()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Label is required");
		}
		var key = input.secretValue() == null ? null : protect(id, c.scope(), c.companyId() == null ? c.ownerUserId() : c.companyId(),
			c.authKind(), input.secretValue());
		if (input.health() != null && input.health() != ConnectionHealth.DISABLED && input.health() != ConnectionHealth.UNVERIFIED) {
			throw ApiException.invalid("INVALID_HEALTH_CHANGE", "Verification determines connection health");
		}
		var health = key != null && input.health() == null ? ConnectionHealth.UNVERIFIED : input.health();
		connections.update(c, input.label() == null ? null : input.label().strip(), key, health, input.isDefault());
		return require(user, companyId, id, false);
	}

	@Transactional
	void delete(AuthenticatedUser user, UUID companyId, UUID id, boolean personalOnly) {
		var target = require(user, companyId, id, personalOnly);
		connections.delete(target.id());
		CliKind cliKind = CliKind.fromAuthKind(target.authKind());
		if (cliKind != null && target.runnerId() == null) {
			localCli.deleteConnectionCredentials(cliKind, target.id());
		}
	}

	record Verification(ConnectionHealth health, String message, List<String> availableModels, Long latencyMs, Instant verifiedAt) {}

	@Transactional
	Verification verify(AuthenticatedUser user, UUID companyId, UUID id, boolean personalOnly) {
		var c = require(user, companyId, id, personalOnly);
		var health = c.health();
		String message;
		CliKind cliKind = CliKind.fromAuthKind(c.authKind());
		if (health == ConnectionHealth.DISABLED) {
			message = "Connection disabled";
		} else if (health == ConnectionHealth.RATE_LIMITED
			&& (c.rateLimitResetAt() == null || c.rateLimitResetAt().isAfter(Instant.now()))) {
			return new Verification(health, "Connection is cooling down", List.of(), null, c.lastVerifiedAt());
		} else if (health == ConnectionHealth.NEEDS_REAUTH && !c.capabilities().requiresLocalRunner()) {
			return new Verification(health, "Reconnect to verify this connection", List.of(), null, c.lastVerifiedAt());
		} else if (c.authKind() == ConnectionAuthKind.MANUAL_HANDOFF) {
			health = ConnectionHealth.HEALTHY;
			message = "Manual handoff available";
		} else if (cliKind != null && companyId == null && c.runnerId() == null) {
			boolean ready = localCli.isConnectionReady(cliKind, c.id());
			health = ready ? ConnectionHealth.HEALTHY : ConnectionHealth.NEEDS_REAUTH;
			message = ready ? cliKind.connectedMessage() : cliKind.expiredMessage();
		} else if (c.capabilities().requiresLocalRunner()) {
			boolean online = companyId == null && c.runnerId() != null
				? connections.boundRunnerAvailable(c.runnerId(), c.ownerUserId(), c.provider(), c.authKind())
				: runnerAvailable(c, companyId);
			health = online ? ConnectionHealth.HEALTHY : ConnectionHealth.OFFLINE;
			message = online ? "Paired runner reports this provider" : "No eligible runner online";
		} else {
			health = ConnectionHealth.UNVERIFIED;
			message = "Key stored. Cloud execution is unavailable.";
		}
		if (!connections.recordVerification(c, health, message,
			health == ConnectionHealth.OFFLINE ? RunFailureKind.RUNNER_OFFLINE :
			health == ConnectionHealth.NEEDS_REAUTH ? RunFailureKind.AUTH_EXPIRED : null)) {
			var latest = require(user, companyId, id, personalOnly);
			return new Verification(latest.health(), "Connection changed during verification", List.of(), null, latest.lastVerifiedAt());
		}
		return new Verification(health, message, List.of(), null, Instant.now());
	}

	@Transactional
	Verification recordCloudVerification(AuthenticatedUser user, UUID companyId, UUID id, boolean personalOnly,
		ConnectionHealth health, String message, List<String> models, Long latencyMs, RunFailureKind failureKind) {
		var c = require(user, companyId, id, personalOnly);
		if (!connections.recordVerification(c, health, message, failureKind)) {
			var latest = require(user, companyId, id, personalOnly);
			return new Verification(latest.health(), "Connection changed during verification", List.of(), null, latest.lastVerifiedAt());
		}
		return new Verification(health, message, models, latencyMs, Instant.now());
	}

	public Optional<ConnectionSummary> eligible(UUID user, UUID company, UUID id) {
		return connections.findAccessible(user, id).filter(c -> c.scope() == ConnectionScope.USER_PERSONAL
			? user.equals(c.ownerUserId()) : company.equals(c.companyId()));
	}

	public Optional<ConnectionSummary> defaultFor(UUID user, UUID company) { return connections.findDefault(user, company); }

	public boolean ownsRunner(UUID id, UUID user, UUID company) { return connections.ownsRunner(id, user, company); }

	boolean runnerAvailable(ConnectionSummary c, UUID company) {
		return runnerAvailable(c, company, null);
	}

	boolean runnerAvailable(ConnectionSummary c, UUID company, UUID pinnedRunner) {
		CliKind cliKind = CliKind.fromAuthKind(c.authKind());
		if (cliKind != null && c.runnerId() == null && pinnedRunner == null) {
			return localCli.isConnectionReady(cliKind, c.id());
		}
		return connections.runnerAvailable(pinnedRunner == null ? c.runnerId() : pinnedRunner, c.ownerUserId(), company, c.provider(), c.authKind());
	}
}
