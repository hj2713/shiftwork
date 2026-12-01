package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.ChatModels.AgentToolGrantView;
import com.shiftwork.domain.ChatModels.ToolConnectionSummary;
import com.shiftwork.domain.ToolConnectionStatus;
import com.shiftwork.domain.ToolKind;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresToolGrantRepository implements ToolGrantRepository {
	private final DSLContext db;

	PostgresToolGrantRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public void insertOAuthState(UUID id, UUID userId, UUID companyId, ToolKind toolKind, String returnOrigin,
		String stateHash, byte[] verifierEncrypted, byte[] verifierIv, Instant expiresAt) {
		db.execute("""
			insert into shiftwork_runtime.tool_oauth_states(
			    id, user_id, company_id, tool_kind, return_origin, state_hash,
			    code_verifier_encrypted, code_verifier_iv, expires_at
			) values (?, ?, ?, ?, ?, ?, ?, ?, cast(? as timestamptz))
			""", id, userId, companyId, toolKind.name(), returnOrigin, stateHash,
			verifierEncrypted, verifierIv, expiresAt);
	}

	@Override
	public Optional<ToolOAuthStateRecord> consumeOAuthState(String stateHash) {
		return db.fetchOptional("""
			update shiftwork_runtime.tool_oauth_states
			   set consumed_at = clock_timestamp()
			 where state_hash = ? and consumed_at is null and expires_at > clock_timestamp()
			 returning id, user_id, company_id, tool_kind, return_origin, code_verifier_encrypted, code_verifier_iv
			""", stateHash).map(r -> new ToolOAuthStateRecord(
			r.get(0, UUID.class),
			r.get(1, UUID.class),
			r.get(2, UUID.class),
			r.get(3, ToolKind.class),
			r.get(4, String.class),
			r.get(5, byte[].class),
			r.get(6, byte[].class)
		));
	}

	@Override
	@Transactional
	public ToolConnectionSummary upsertConnection(UUID id, UUID companyId, UUID ownerUserId, ToolKind toolKind,
		String accountLabel, byte[] encryptedRefreshToken, byte[] refreshIv,
		byte[] encryptedAccessToken, byte[] accessIv, Instant accessExpiresAt) {
		UUID savedId = db.fetchSingle("""
			insert into shiftwork_runtime.user_tool_connections(
			    id, company_id, owner_user_id, tool_kind, account_label,
			    encrypted_refresh_token, refresh_iv, encrypted_access_token, access_iv, access_expires_at, status
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as timestamptz), 'CONNECTED')
			on conflict (company_id, owner_user_id, tool_kind, account_label) do update
			   set encrypted_refresh_token = coalesce(excluded.encrypted_refresh_token, shiftwork_runtime.user_tool_connections.encrypted_refresh_token),
			       refresh_iv = coalesce(excluded.refresh_iv, shiftwork_runtime.user_tool_connections.refresh_iv),
			       encrypted_access_token = excluded.encrypted_access_token,
			       access_iv = excluded.access_iv,
			       access_expires_at = excluded.access_expires_at,
			       status = 'CONNECTED',
			       updated_at = clock_timestamp()
			 returning id
			""", id, companyId, ownerUserId, toolKind.name(), accountLabel,
			encryptedRefreshToken, refreshIv, encryptedAccessToken, accessIv, accessExpiresAt).get(0, UUID.class);
		return findConnection(companyId, ownerUserId, savedId).orElseThrow();
	}

	@Override
	public List<ToolConnectionSummary> listConnections(UUID companyId, UUID ownerUserId) {
		return db.fetch("""
			select id, company_id, tool_kind, account_label, status, created_at
			  from shiftwork_runtime.user_tool_connections
			 where company_id = ? and owner_user_id = ?
			 order by created_at desc, id
			""", companyId, ownerUserId).map(this::mapConnection);
	}

	@Override
	public Optional<ToolConnectionSummary> findConnection(UUID companyId, UUID ownerUserId, UUID connectionId) {
		return db.fetchOptional("""
			select id, company_id, tool_kind, account_label, status, created_at
			  from shiftwork_runtime.user_tool_connections
			 where company_id = ? and owner_user_id = ? and id = ?
			""", companyId, ownerUserId, connectionId).map(this::mapConnection);
	}

	@Override
	public Optional<ToolConnectionTokenRecord> lockConnectionForRefresh(UUID connectionId) {
		return db.fetchOptional("""
			select id, company_id, owner_user_id, tool_kind, account_label,
			       encrypted_refresh_token, refresh_iv, encrypted_access_token, access_iv, access_expires_at,
			       status, token_generation
			  from shiftwork_runtime.user_tool_connections
			 where id = ?
			 for update
			""", connectionId).map(r -> new ToolConnectionTokenRecord(
			r.get(0, UUID.class),
			r.get(1, UUID.class),
			r.get(2, UUID.class),
			r.get(3, ToolKind.class),
			r.get(4, String.class),
			r.get(5, byte[].class),
			r.get(6, byte[].class),
			r.get(7, byte[].class),
			r.get(8, byte[].class),
			r.get(9, Instant.class),
			r.get(10, ToolConnectionStatus.class),
			r.get(11, long.class)
		));
	}

	@Override
	public void updateConnectionAccessToken(UUID connectionId, byte[] encryptedAccessToken, byte[] accessIv,
		Instant accessExpiresAt, byte[] encryptedRefreshToken, byte[] refreshIv) {
		db.execute("""
			update shiftwork_runtime.user_tool_connections
			   set encrypted_access_token = ?, access_iv = ?, access_expires_at = cast(? as timestamptz),
			       encrypted_refresh_token = coalesce(?, encrypted_refresh_token),
			       refresh_iv = coalesce(?, refresh_iv),
			       token_generation = token_generation + 1,
			       status = 'CONNECTED',
			       updated_at = clock_timestamp()
			 where id = ?
			""", encryptedAccessToken, accessIv, accessExpiresAt, encryptedRefreshToken, refreshIv, connectionId);
	}

	@Override
	public boolean updateConnectionAccessTokenIfGeneration(UUID connectionId, long expectedGeneration,
		byte[] encryptedAccessToken, byte[] accessIv, Instant accessExpiresAt,
		byte[] encryptedRefreshToken, byte[] refreshIv) {
		return db.execute("""
			update shiftwork_runtime.user_tool_connections
			   set encrypted_access_token = ?, access_iv = ?, access_expires_at = cast(? as timestamptz),
			       encrypted_refresh_token = coalesce(?, encrypted_refresh_token),
			       refresh_iv = coalesce(?, refresh_iv),
			       token_generation = token_generation + 1,
			       status = 'CONNECTED',
			       updated_at = clock_timestamp()
			 where id = ? and token_generation = ?
			""", encryptedAccessToken, accessIv, accessExpiresAt, encryptedRefreshToken, refreshIv,
			connectionId, expectedGeneration) == 1;
	}

	@Override
	public void markConnectionStatus(UUID connectionId, ToolConnectionStatus status) {
		db.execute("""
			update shiftwork_runtime.user_tool_connections
			   set status = ?, updated_at = clock_timestamp()
			 where id = ?
			""", status.name(), connectionId);
	}

	@Override
	@Transactional
	public List<UUID> deleteConnection(UUID companyId, UUID ownerUserId, UUID connectionId) {
		List<UUID> affectedAgents = db.fetch("""
			select distinct agent_id
			  from shiftwork_runtime.agent_tool_grants
			 where company_id = ? and owner_user_id = ? and tool_connection_id = ?
			""", companyId, ownerUserId, connectionId).map(r -> r.get(0, UUID.class));
		int deleted = db.execute("""
			delete from shiftwork_runtime.user_tool_connections
			 where company_id = ? and owner_user_id = ? and id = ?
			""", companyId, ownerUserId, connectionId);
		if (deleted > 0 && !affectedAgents.isEmpty()) {
			db.execute("""
				update shiftwork_agent.agents
				   set permissions_version = permissions_version + 1, updated_at = clock_timestamp()
				 where company_id = ? and id = any(cast(? as uuid[]))
				""", companyId, affectedAgents.toArray(UUID[]::new));
		}
		return deleted > 0 ? affectedAgents : List.of();
	}

	@Override
	public List<AgentToolGrantView> listGrants(UUID companyId, UUID agentId) {
		return db.fetch("""
			select g.id, g.agent_id, g.tool_connection_id, c.tool_kind, c.account_label, g.capability_mask, g.updated_at
			  from shiftwork_runtime.agent_tool_grants g
			  join shiftwork_runtime.user_tool_connections c on c.id = g.tool_connection_id
			 where g.company_id = ? and g.agent_id = ?
			 order by g.created_at asc, g.id
			""", companyId, agentId).map(this::mapGrant);
	}

	@Override
	@Transactional
	public AgentToolGrantView upsertGrant(UUID companyId, UUID agentId, UUID toolConnectionId,
		UUID ownerUserId, long capabilityMask) {
		UUID grantId = db.fetchSingle("""
			insert into shiftwork_runtime.agent_tool_grants(
			    company_id, agent_id, tool_connection_id, owner_user_id, capability_mask
			) values (?, ?, ?, ?, ?)
			on conflict (agent_id, tool_connection_id) do update
			   set capability_mask = excluded.capability_mask,
			       updated_at = clock_timestamp()
			 returning id
			""", companyId, agentId, toolConnectionId, ownerUserId, capabilityMask).get(0, UUID.class);
		db.execute("""
			update shiftwork_agent.agents
			   set permissions_version = permissions_version + 1, updated_at = clock_timestamp()
			 where company_id = ? and id = ?
			""", companyId, agentId);
		return db.fetchSingle("""
			select g.id, g.agent_id, g.tool_connection_id, c.tool_kind, c.account_label, g.capability_mask, g.updated_at
			  from shiftwork_runtime.agent_tool_grants g
			  join shiftwork_runtime.user_tool_connections c on c.id = g.tool_connection_id
			 where g.id = ?
			""", grantId).map(this::mapGrant);
	}

	@Override
	@Transactional
	public boolean deleteGrant(UUID companyId, UUID agentId, UUID ownerUserId, UUID grantId) {
		int deleted = db.execute("""
			delete from shiftwork_runtime.agent_tool_grants
			 where company_id = ? and agent_id = ? and owner_user_id = ? and id = ?
			""", companyId, agentId, ownerUserId, grantId);
		if (deleted == 0) return false;
		db.execute("""
			update shiftwork_agent.agents
			   set permissions_version = permissions_version + 1, updated_at = clock_timestamp()
			 where company_id = ? and id = ?
			""", companyId, agentId);
		return true;
	}

	@Override
	public Optional<EffectiveAgentToolGrants> loadEffectiveGrants(UUID agentId) {
		var agent = db.fetchOptional("""
			select id, company_id, responsible_user_id, permissions_version
			  from shiftwork_agent.agents
			 where id = ?
			""", agentId);
		if (agent.isEmpty()) return Optional.empty();
		Record a = agent.get();
		UUID companyId = a.get("company_id", UUID.class);
		UUID responsibleUserId = a.get("responsible_user_id", UUID.class);
		int version = a.get("permissions_version", int.class);
		List<GrantedToolConnection> grants = db.fetch("""
			select g.id, g.tool_connection_id, c.tool_kind, c.account_label, g.capability_mask, c.status
			  from shiftwork_runtime.agent_tool_grants g
			  join shiftwork_runtime.user_tool_connections c on c.id = g.tool_connection_id
			 where g.agent_id = ? and g.company_id = ? and g.owner_user_id = c.owner_user_id
			   and c.status = 'CONNECTED'
			""", agentId, companyId).map(r -> new GrantedToolConnection(
			r.get(0, UUID.class),
			r.get(1, UUID.class),
			r.get(2, ToolKind.class),
			r.get(3, String.class),
			r.get(4, long.class),
			r.get(5, ToolConnectionStatus.class)
		));
		return Optional.of(new EffectiveAgentToolGrants(agentId, companyId, responsibleUserId, version, grants));
	}

	private ToolConnectionSummary mapConnection(Record r) {
		return new ToolConnectionSummary(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("tool_kind", ToolKind.class),
			r.get("account_label", String.class),
			r.get("status", ToolConnectionStatus.class),
			r.get("created_at", Instant.class)
		);
	}

	private AgentToolGrantView mapGrant(Record r) {
		return new AgentToolGrantView(
			r.get("id", UUID.class),
			r.get("agent_id", UUID.class),
			r.get("tool_connection_id", UUID.class),
			r.get("tool_kind", ToolKind.class),
			r.get("account_label", String.class),
			r.get("capability_mask", long.class),
			r.get("updated_at", Instant.class)
		);
	}
}
