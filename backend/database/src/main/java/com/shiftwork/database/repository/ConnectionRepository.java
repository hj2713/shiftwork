package com.shiftwork.database.repository;

import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConnectionRepository extends ShiftworkRepository {
	record NewConnection(UUID id, UUID userId, UUID companyId, ConnectionScope scope, String label,
		ProviderKind provider, ConnectionAuthKind authKind, UUID runnerId, String defaultModel,
		boolean isDefault, ProtectedKey key) {}

	record ProtectedKey(byte[] ciphertext, byte[] iv, String last4) {}

	record OAuthStateRecord(UUID id, UUID userId, UUID companyId, String label, boolean isDefault,
		String returnOrigin, byte[] codeVerifierEncrypted, byte[] codeVerifierIv, UUID reconnectConnectionId) {
		public OAuthStateRecord(UUID id, UUID userId, UUID companyId, String label, boolean isDefault,
			String returnOrigin, byte[] codeVerifierEncrypted, byte[] codeVerifierIv) {
			this(id, userId, companyId, label, isDefault, returnOrigin, codeVerifierEncrypted, codeVerifierIv, null);
		}
	}

	record OAuthTokenRecord(UUID connectionId, UUID ownerUserId, UUID companyId, ConnectionScope scope,
		ConnectionAuthKind authKind, ConnectionHealth health, byte[] encryptedSecret, byte[] secretIv,
		Instant accessExpiresAt, long tokenGeneration) {
		public OAuthTokenRecord(UUID connectionId, UUID ownerUserId, UUID companyId, ConnectionScope scope,
			ConnectionAuthKind authKind, ConnectionHealth health, byte[] encryptedSecret, byte[] secretIv,
			Instant accessExpiresAt) {
			this(connectionId, ownerUserId, companyId, scope, authKind, health, encryptedSecret, secretIv, accessExpiresAt, 1L);
		}
	}

	List<ConnectionSummary> list(UUID userId, UUID companyId);
	Optional<ConnectionSummary> findAccessible(UUID userId, UUID id);
	Optional<ConnectionSummary> findDefault(UUID userId, UUID companyId);
	boolean runnerAvailable(UUID runnerId, UUID userId, UUID companyId, ProviderKind provider, ConnectionAuthKind kind);
	boolean boundRunnerAvailable(UUID runnerId, UUID userId, ProviderKind provider, ConnectionAuthKind kind);
	boolean ownsRunner(UUID runnerId, UUID userId, UUID companyId);

	void insert(NewConnection connection);
	void insert(NewConnection connection, ConnectionHealth initialHealth, String healthMessage);
	void insertCloudOAuth(NewConnection connection, Instant accessExpiresAt, Instant refreshRotatedAt, String accountLabel);
	default void insertOAuthState(UUID id, UUID userId, UUID companyId, String label, boolean isDefault,
		String returnOrigin, String stateHash, byte[] verifierEncrypted, byte[] verifierIv, Instant expiresAt) {
		insertOAuthState(id, userId, companyId, label, isDefault, returnOrigin, stateHash, verifierEncrypted, verifierIv,
			expiresAt, null);
	}
	void insertOAuthState(UUID id, UUID userId, UUID companyId, String label, boolean isDefault,
		String returnOrigin, String stateHash, byte[] verifierEncrypted, byte[] verifierIv, Instant expiresAt,
		UUID reconnectConnectionId);
	Optional<OAuthStateRecord> consumeOAuthState(String stateHash);
	Optional<OAuthTokenRecord> lockOAuthConnection(UUID connectionId);
	void updateOAuthTokens(UUID connectionId, ProtectedKey key, Instant accessExpiresAt, Instant refreshRotatedAt);
	default boolean updateOAuthTokensIfGeneration(UUID connectionId, long expectedGeneration, ProtectedKey key,
		Instant accessExpiresAt, Instant refreshRotatedAt) {
		updateOAuthTokens(connectionId, key, accessExpiresAt, refreshRotatedAt);
		return true;
	}
	default boolean reconnectCloudOAuth(UUID connectionId, UUID ownerUserId, ProtectedKey key, Instant accessExpiresAt,
		Instant refreshRotatedAt) {
		updateOAuthTokens(connectionId, key, accessExpiresAt, refreshRotatedAt);
		return true;
	}
	void updateHealth(UUID connectionId, ConnectionHealth health, RunFailureKind error, String message, Instant rateLimitResetAt);
	void update(ConnectionSummary current, String label, ProtectedKey key, ConnectionHealth health, Boolean isDefault);
	void delete(UUID id);
	boolean recordVerification(ConnectionSummary observed, ConnectionHealth health, String message, RunFailureKind error);
}
