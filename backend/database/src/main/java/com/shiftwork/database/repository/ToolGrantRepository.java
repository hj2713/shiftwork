package com.shiftwork.database.repository;

import com.shiftwork.domain.ChatModels.AgentToolGrantView;
import com.shiftwork.domain.ChatModels.ToolConnectionSummary;
import com.shiftwork.domain.ToolConnectionStatus;
import com.shiftwork.domain.ToolKind;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ToolGrantRepository extends ShiftworkRepository {
	record ToolOAuthStateRecord(
		UUID id,
		UUID userId,
		UUID companyId,
		ToolKind toolKind,
		String returnOrigin,
		byte[] codeVerifierEncrypted,
		byte[] codeVerifierIv
	) {}

	record ToolConnectionTokenRecord(
		UUID id,
		UUID companyId,
		UUID ownerUserId,
		ToolKind toolKind,
		String accountLabel,
		byte[] encryptedRefreshToken,
		byte[] refreshIv,
		byte[] encryptedAccessToken,
		byte[] accessIv,
		Instant accessExpiresAt,
		ToolConnectionStatus status,
		long tokenGeneration
	) {
		public ToolConnectionTokenRecord(
			UUID id,
			UUID companyId,
			UUID ownerUserId,
			ToolKind toolKind,
			String accountLabel,
			byte[] encryptedRefreshToken,
			byte[] refreshIv,
			byte[] encryptedAccessToken,
			byte[] accessIv,
			Instant accessExpiresAt,
			ToolConnectionStatus status
		) {
			this(id, companyId, ownerUserId, toolKind, accountLabel, encryptedRefreshToken, refreshIv,
				encryptedAccessToken, accessIv, accessExpiresAt, status, 1L);
		}
	}

	record GrantedToolConnection(
		UUID grantId,
		UUID toolConnectionId,
		ToolKind toolKind,
		String accountLabel,
		long capabilityMask,
		ToolConnectionStatus connectionStatus
	) {}

	record EffectiveAgentToolGrants(
		UUID agentId,
		UUID companyId,
		UUID responsibleUserId,
		int permissionsVersion,
		List<GrantedToolConnection> grants
	) {}

	void insertOAuthState(UUID id, UUID userId, UUID companyId, ToolKind toolKind, String returnOrigin,
		String stateHash, byte[] verifierEncrypted, byte[] verifierIv, Instant expiresAt);

	Optional<ToolOAuthStateRecord> consumeOAuthState(String stateHash);

	ToolConnectionSummary upsertConnection(UUID id, UUID companyId, UUID ownerUserId, ToolKind toolKind,
		String accountLabel, byte[] encryptedRefreshToken, byte[] refreshIv,
		byte[] encryptedAccessToken, byte[] accessIv, Instant accessExpiresAt);

	List<ToolConnectionSummary> listConnections(UUID companyId, UUID ownerUserId);

	Optional<ToolConnectionSummary> findConnection(UUID companyId, UUID ownerUserId, UUID connectionId);

	Optional<ToolConnectionTokenRecord> lockConnectionForRefresh(UUID connectionId);

	void updateConnectionAccessToken(UUID connectionId, byte[] encryptedAccessToken, byte[] accessIv,
		Instant accessExpiresAt, byte[] encryptedRefreshToken, byte[] refreshIv);

	default boolean updateConnectionAccessTokenIfGeneration(UUID connectionId, long expectedGeneration,
		byte[] encryptedAccessToken, byte[] accessIv, Instant accessExpiresAt,
		byte[] encryptedRefreshToken, byte[] refreshIv) {
		updateConnectionAccessToken(connectionId, encryptedAccessToken, accessIv, accessExpiresAt,
			encryptedRefreshToken, refreshIv);
		return true;
	}

	void markConnectionStatus(UUID connectionId, ToolConnectionStatus status);

	List<UUID> deleteConnection(UUID companyId, UUID ownerUserId, UUID connectionId);

	List<AgentToolGrantView> listGrants(UUID companyId, UUID agentId);

	AgentToolGrantView upsertGrant(UUID companyId, UUID agentId, UUID toolConnectionId,
		UUID ownerUserId, long capabilityMask);

	boolean deleteGrant(UUID companyId, UUID agentId, UUID ownerUserId, UUID grantId);

	Optional<EffectiveAgentToolGrants> loadEffectiveGrants(UUID agentId);
}
