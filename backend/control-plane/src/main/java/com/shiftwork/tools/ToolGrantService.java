package com.shiftwork.tools;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ToolGrantRepository;
import com.shiftwork.domain.ChatModels.AgentToolGrantView;
import com.shiftwork.domain.ChatModels.ToolConnectionSummary;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.domain.ToolConnectionStatus;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.security.CapabilityTokenService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ToolGrantService {
	private final ToolGrantRepository repo;
	private final CompanyService companies;
	private final CurrentUserService users;
	private final AgentService agents;
	private final CapabilityTokenService capabilityTokens;

	ToolGrantService(ToolGrantRepository repo, CompanyService companies, CurrentUserService users,
		AgentService agents, CapabilityTokenService capabilityTokens) {
		this.repo = repo;
		this.companies = companies;
		this.users = users;
		this.agents = agents;
		this.capabilityTokens = capabilityTokens;
	}

	public record MintedAgentCapabilities(
		String capabilityToken,
		List<CapabilityTokenService.GrantedTool> grantedTools
	) {}

	public List<ToolConnectionSummary> listMyConnections(AuthenticatedUser user, UUID companyId) {
		UUID ownerId = companies.requireOwner(user, companyId);
		return repo.listConnections(companyId, ownerId);
	}

	@Transactional
	public void deleteMyConnection(AuthenticatedUser user, UUID companyId, UUID toolConnectionId) {
		UUID ownerId = companies.requireOwner(user, companyId);
		repo.findConnection(companyId, ownerId, toolConnectionId).orElseThrow(ApiException::notFound);
		List<UUID> affectedAgents = repo.deleteConnection(companyId, ownerId, toolConnectionId);
		capabilityTokens.revokeConnection(toolConnectionId, affectedAgents);
	}

	public List<AgentToolGrantView> listAgentGrants(AuthenticatedUser user, UUID companyId, UUID agentId) {
		companies.requireOwner(user, companyId);
		agents.get(user, companyId, agentId);
		return repo.listGrants(companyId, agentId);
	}

	@Transactional
	public AgentToolGrantView upsertAgentGrant(AuthenticatedUser user, UUID companyId, UUID agentId,
		UUID toolConnectionId, long capabilityMask) {
		UUID ownerId = companies.requireOwner(user, companyId);
		var agent = agents.get(user, companyId, agentId);
		if (!agent.responsibleUserId().equals(ownerId)) {
			throw ApiException.notFound();
		}
		if (!ToolCapabilityFlag.isSupportedGmailMask(capabilityMask)) {
			throw ApiException.invalid("INVALID_CAPABILITY_MASK", "Capability mask must be 1 (metadata) or 3 (read messages).");
		}
		var conn = repo.findConnection(companyId, ownerId, toolConnectionId).orElseThrow(ApiException::notFound);
		if (conn.status() == ToolConnectionStatus.REVOKED) {
			throw ApiException.conflict("TOOL_CONNECTION_REVOKED", "Reconnect Gmail before granting access.");
		}
		var saved = repo.upsertGrant(companyId, agentId, toolConnectionId, ownerId, capabilityMask);
		var effective = repo.loadEffectiveGrants(agentId);
		effective.ifPresent(e -> capabilityTokens.cacheGrants(agentId, e.permissionsVersion(), toGrantedTools(e)));
		return saved;
	}

	@Transactional
	public void deleteAgentGrant(AuthenticatedUser user, UUID companyId, UUID agentId, UUID grantId) {
		UUID ownerId = companies.requireOwner(user, companyId);
		agents.get(user, companyId, agentId);
		if (!repo.deleteGrant(companyId, agentId, ownerId, grantId)) {
			throw ApiException.notFound();
		}
		var effective = repo.loadEffectiveGrants(agentId);
		int bumpedVersion = effective.map(ToolGrantRepository.EffectiveAgentToolGrants::permissionsVersion).orElse(2);
		capabilityTokens.revokeGrant(agentId, grantId, bumpedVersion);
		effective.ifPresent(e -> capabilityTokens.cacheGrants(agentId, e.permissionsVersion(), toGrantedTools(e)));
	}

	public Optional<MintedAgentCapabilities> mintRunCapabilities(UUID runId, UUID agentId) {
		return mintRunCapabilities(runId, agentId, 900L);
	}

	public Optional<MintedAgentCapabilities> mintRunCapabilities(UUID runId, UUID agentId, long ttlSeconds) {
		var effectiveOpt = repo.loadEffectiveGrants(agentId);
		if (effectiveOpt.isEmpty()) return Optional.empty();
		var effective = effectiveOpt.get();
		List<CapabilityTokenService.GrantedTool> cached = capabilityTokens.getCachedGrants(agentId, effective.permissionsVersion());
		if (cached == null) {
			cached = toGrantedTools(effective);
			capabilityTokens.cacheGrants(agentId, effective.permissionsVersion(), cached);
		}
		long effectiveTtl = Math.max(900L, ttlSeconds);
		String token = capabilityTokens.mint(runId, effective.companyId(), effective.responsibleUserId(),
			effective.agentId(), effective.permissionsVersion(), cached, effectiveTtl);
		return Optional.of(new MintedAgentCapabilities(token, cached));
	}

	/**
	 * Mints a short-lived D-129 capability token scoped to {@code (runId, companyId, ownerUserId, agentId)}
	 * for Shiftwork company task tools even when the agent has zero external OAuth tool grants.
	 */
	public Optional<String> mintAgentRunToken(UUID runId, UUID agentId) {
		return mintRunCapabilities(runId, agentId).map(MintedAgentCapabilities::capabilityToken);
	}

	public Optional<String> mintAgentRunToken(UUID runId, UUID agentId, long minTtlSeconds) {
		return mintRunCapabilities(runId, agentId, minTtlSeconds).map(MintedAgentCapabilities::capabilityToken);
	}

	public Optional<UUID> findFirstGrantedConnectionId(UUID agentId, ToolKind toolKind) {
		return repo.loadEffectiveGrants(agentId)
			.flatMap(e -> e.grants().stream()
				.filter(g -> g.toolKind() == toolKind)
				.map(ToolGrantRepository.GrantedToolConnection::toolConnectionId)
				.findFirst());
	}

	UUID resolveCompanyOwner(AuthenticatedUser user, UUID companyId) {
		return companies.requireOwner(user, companyId);
	}

	UUID resolveUserId(AuthenticatedUser user) {
		return users.resolveOrCreateUserId(user);
	}

	void saveOAuthState(UUID id, UUID userId, UUID companyId, ToolKind toolKind, String returnOrigin,
		String stateHash, byte[] verifierEncrypted, byte[] verifierIv, Instant expiresAt) {
		repo.insertOAuthState(id, userId, companyId, toolKind, returnOrigin, stateHash,
			verifierEncrypted, verifierIv, expiresAt);
	}

	Optional<ToolGrantRepository.ToolOAuthStateRecord> consumeOAuthState(String stateHash) {
		return repo.consumeOAuthState(stateHash);
	}

	ToolConnectionSummary upsertGmailConnection(UUID id, UUID companyId, UUID ownerUserId, String accountLabel,
		byte[] encRefresh, byte[] refreshIv, byte[] encAccess, byte[] accessIv, Instant accessExpiresAt) {
		return repo.upsertConnection(id, companyId, ownerUserId, ToolKind.GMAIL_READONLY, accountLabel,
			encRefresh, refreshIv, encAccess, accessIv, accessExpiresAt);
	}

	Optional<ToolGrantRepository.ToolConnectionTokenRecord> lockConnectionForRefresh(UUID connectionId) {
		return repo.lockConnectionForRefresh(connectionId);
	}

	void updateConnectionAccessToken(UUID connectionId, byte[] encAccess, byte[] accessIv,
		Instant accessExpiresAt, byte[] encRefresh, byte[] refreshIv) {
		repo.updateConnectionAccessToken(connectionId, encAccess, accessIv, accessExpiresAt, encRefresh, refreshIv);
	}

	boolean updateConnectionAccessTokenIfGeneration(UUID connectionId, long expectedGeneration, byte[] encAccess,
		byte[] accessIv, Instant accessExpiresAt, byte[] encRefresh, byte[] refreshIv) {
		return repo.updateConnectionAccessTokenIfGeneration(connectionId, expectedGeneration, encAccess, accessIv,
			accessExpiresAt, encRefresh, refreshIv);
	}

	void markConnectionStatus(UUID connectionId, ToolConnectionStatus status) {
		repo.markConnectionStatus(connectionId, status);
	}

	private static List<CapabilityTokenService.GrantedTool> toGrantedTools(ToolGrantRepository.EffectiveAgentToolGrants e) {
		return e.grants().stream()
			.map(g -> new CapabilityTokenService.GrantedTool(
				g.grantId(), g.toolConnectionId(), g.toolKind(), g.accountLabel(), g.capabilityMask()))
			.toList();
	}
}
