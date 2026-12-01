package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresConnectionRepository implements ConnectionRepository {
	private static final String PROJECTION = """
		select c.id, c.company_id, c.owner_user_id, coalesce(u.display_name, u.email) as owner_label,
		       c.label, c.provider, c.auth_kind, c.scope, c.health, c.secret_last4, c.base_url,
		       c.bound_runner_id, r.name as runner_name, c.rate_limit_reset_at, c.last_verified_at,
		       c.last_error_kind, c.health_message, c.created_at, c.updated_at
		  from shiftwork_runtime.ai_connections c
		  left join shiftwork_auth.users u on u.id = c.owner_user_id
		  left join shiftwork_runtime.local_runners r on r.id = c.bound_runner_id
		""";
	private static final String PERSONAL = " where c.scope = 'USER_PERSONAL' and c.owner_user_id = ?";
	private static final String COMPANY = " where c.scope = 'COMPANY_SHARED_ORG_API' and c.company_id = ?";
	private final DSLContext db;

	PostgresConnectionRepository(DSLContext db) { this.db = db; }

	@Override
	public List<ConnectionSummary> list(UUID userId, UUID companyId) {
		return db.fetch(PROJECTION + (companyId == null ? PERSONAL : COMPANY) + " order by c.label, c.id",
			companyId == null ? userId : companyId).map(this::summary);
	}

	@Override
	public Optional<ConnectionSummary> findAccessible(UUID userId, UUID id) {
		return db.fetchOptional(PROJECTION + """
			 where c.id = ? and ((c.scope = 'USER_PERSONAL' and c.owner_user_id = ?) or exists (
			  select 1 from shiftwork_company.company_memberships m
			   where m.company_id = c.company_id and m.user_id = ? and m.role = 'OWNER'))
			""", id, userId, userId).map(this::summary);
	}

	@Override
	public Optional<ConnectionSummary> findDefault(UUID userId, UUID companyId) {
		return db.fetchOptional(PROJECTION + (companyId == null ? PERSONAL : COMPANY) + " and c.is_default",
			companyId == null ? userId : companyId).map(this::summary);
	}

	@Override
	public boolean ownsRunner(UUID runnerId, UUID userId, UUID companyId) {
		return db.fetchOne("""
			select exists(select from shiftwork_runtime.local_runners where id = ? and owner_user_id = ?
			 and (cast(? as uuid) is null or company_id is null or company_id = ?) and revoked_at is null)
			""", runnerId, userId, companyId, companyId).get(0, boolean.class);
	}

	@Override
	public boolean runnerAvailable(UUID runnerId, UUID userId, UUID companyId, ProviderKind provider, ConnectionAuthKind kind) {
		return findOnlineRunner(runnerId, userId, companyId, provider, kind, false);
	}

	@Override
	public boolean boundRunnerAvailable(UUID runnerId, UUID userId, ProviderKind provider, ConnectionAuthKind kind) {
		if (runnerId == null) return false;
		return findOnlineRunner(runnerId, userId, null, provider, kind, true);
	}

	private boolean findOnlineRunner(UUID runnerId, UUID userId, UUID companyId, ProviderKind provider,
		ConnectionAuthKind kind, boolean verifyBoundDevice) {
		return db.fetchOne("""
			select exists(select from shiftwork_runtime.local_runners where owner_user_id = ?
			   and (cast(? as uuid) is null or id = ?) and (? or company_id is null or company_id = ?)
			   and revoked_at is null and expires_at > now() and status = 'ONLINE'
			   and last_heartbeat_at > now() - interval '45 seconds'
			   and supported_providers @> jsonb_build_array(cast(? as text))
			   and capabilities_json->'supportedAuthKinds' @> jsonb_build_array(cast(? as text)))
			""", userId, runnerId, runnerId, verifyBoundDevice, companyId, provider.name(), kind.name()).get(0, boolean.class);
	}

	@Override
	@Transactional
	public void insert(NewConnection c) {
		insert(c, ConnectionHealth.UNVERIFIED, null);
	}

	@Override
	@Transactional
	public void insert(NewConnection c, ConnectionHealth initialHealth, String healthMessage) {
		if (c.isDefault()) clearDefault(c.userId(), c.companyId());
		ProtectedKey key = c.key();
		db.execute("""
			insert into shiftwork_runtime.ai_connections(id, owner_user_id, company_id, scope, label, provider,
			 auth_kind, bound_runner_id, default_model, is_default, encrypted_secret, secret_iv, secret_last4,
			 health, health_message, last_verified_at)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, case when ? = 'HEALTHY' then clock_timestamp() else null end)
			""", c.id(), c.userId(), c.companyId(), c.scope().name(), c.label(), c.provider().name(), c.authKind().name(),
			c.runnerId(), c.defaultModel(), c.isDefault(), key == null ? null : key.ciphertext(),
			key == null ? null : key.iv(), key == null ? null : key.last4(),
			initialHealth.name(), healthMessage, initialHealth.name());
	}

	@Override
	@Transactional
	public void insertCloudOAuth(NewConnection c, Instant accessExpiresAt, Instant refreshRotatedAt, String accountLabel) {
		if (c.isDefault()) clearDefault(c.userId(), c.companyId());
		ProtectedKey key = c.key();
		db.execute("""
			insert into shiftwork_runtime.ai_connections(id, owner_user_id, company_id, scope, label, provider,
			 auth_kind, bound_runner_id, default_model, is_default, encrypted_secret, secret_iv, secret_last4,
			 health, health_message, last_verified_at, oauth_access_expires_at, oauth_refresh_rotated_at, oauth_account_label)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'HEALTHY', 'Connected via ChatGPT', clock_timestamp(),
			 cast(? as timestamptz), cast(? as timestamptz), ?)
			""", c.id(), c.userId(), c.companyId(), c.scope().name(), c.label(), c.provider().name(), c.authKind().name(),
			c.runnerId(), c.defaultModel(), c.isDefault(), key == null ? null : key.ciphertext(),
			key == null ? null : key.iv(), key == null ? null : key.last4(),
			accessExpiresAt, refreshRotatedAt, accountLabel);
	}

	@Override
	public void insertOAuthState(UUID id, UUID userId, UUID companyId, String label, boolean isDefault,
		String returnOrigin, String stateHash, byte[] verifierEncrypted, byte[] verifierIv, Instant expiresAt,
		UUID reconnectConnectionId) {
		db.execute("""
			insert into shiftwork_runtime.oauth_login_states(id, user_id, company_id, label, is_default,
			 return_origin, state_hash, code_verifier_encrypted, code_verifier_iv, expires_at, reconnect_connection_id)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as timestamptz), ?)
			""", id, userId, companyId, label, isDefault, returnOrigin, stateHash, verifierEncrypted, verifierIv,
			expiresAt, reconnectConnectionId);
	}

	@Override
	public Optional<OAuthStateRecord> consumeOAuthState(String stateHash) {
		return db.fetchOptional("""
			update shiftwork_runtime.oauth_login_states
			   set consumed_at = clock_timestamp()
			 where state_hash = ? and consumed_at is null and expires_at > clock_timestamp()
			 returning id, user_id, company_id, label, is_default, return_origin, code_verifier_encrypted, code_verifier_iv, reconnect_connection_id
			""", stateHash).map(row -> new OAuthStateRecord(
			row.get(0, UUID.class), row.get(1, UUID.class), row.get(2, UUID.class),
			row.get(3, String.class), row.get(4, boolean.class), row.get(5, String.class),
			row.get(6, byte[].class), row.get(7, byte[].class), row.get(8, UUID.class)));
	}

	@Override
	public Optional<OAuthTokenRecord> lockOAuthConnection(UUID connectionId) {
		return db.fetchOptional("""
			select id, owner_user_id, company_id, scope, auth_kind, health, encrypted_secret, secret_iv,
			       oauth_access_expires_at, oauth_token_generation
			  from shiftwork_runtime.ai_connections
			 where id = ?
			 for update
			""", connectionId).map(row -> new OAuthTokenRecord(
			row.get(0, UUID.class), row.get(1, UUID.class), row.get(2, UUID.class),
			row.get(3, ConnectionScope.class), row.get(4, ConnectionAuthKind.class), row.get(5, ConnectionHealth.class),
			row.get(6, byte[].class), row.get(7, byte[].class), row.get(8, Instant.class),
			row.get(9, long.class)));
	}

	@Override
	public void updateOAuthTokens(UUID connectionId, ProtectedKey key, Instant accessExpiresAt, Instant refreshRotatedAt) {
		db.execute("""
			update shiftwork_runtime.ai_connections
			   set encrypted_secret = ?, secret_iv = ?, secret_last4 = ?,
			       oauth_access_expires_at = cast(? as timestamptz),
			       oauth_refresh_rotated_at = cast(? as timestamptz),
			       oauth_token_generation = oauth_token_generation + 1,
			       health = 'HEALTHY', last_error_kind = null, health_message = 'ChatGPT token refreshed',
			       last_verified_at = clock_timestamp(), updated_at = clock_timestamp()
			 where id = ?
			""", key.ciphertext(), key.iv(), key.last4(), accessExpiresAt, refreshRotatedAt, connectionId);
	}

	@Override
	public boolean updateOAuthTokensIfGeneration(UUID connectionId, long expectedGeneration, ProtectedKey key,
		Instant accessExpiresAt, Instant refreshRotatedAt) {
		return db.execute("""
			update shiftwork_runtime.ai_connections
			   set encrypted_secret = ?, secret_iv = ?, secret_last4 = ?,
			       oauth_access_expires_at = cast(? as timestamptz),
			       oauth_refresh_rotated_at = cast(? as timestamptz),
			       oauth_token_generation = oauth_token_generation + 1,
			       health = 'HEALTHY', last_error_kind = null, health_message = 'ChatGPT token refreshed',
			       last_verified_at = clock_timestamp(), updated_at = clock_timestamp()
			 where id = ? and oauth_token_generation = ?
			""", key.ciphertext(), key.iv(), key.last4(), accessExpiresAt, refreshRotatedAt,
			connectionId, expectedGeneration) == 1;
	}

	@Override
	public boolean reconnectCloudOAuth(UUID connectionId, UUID ownerUserId, ProtectedKey key, Instant accessExpiresAt,
		Instant refreshRotatedAt) {
		return db.execute("""
			update shiftwork_runtime.ai_connections
			   set encrypted_secret = ?, secret_iv = ?, secret_last4 = ?,
			       oauth_access_expires_at = cast(? as timestamptz),
			       oauth_refresh_rotated_at = cast(? as timestamptz),
			       oauth_token_generation = oauth_token_generation + 1,
			       health = 'HEALTHY', last_error_kind = null, rate_limit_reset_at = null,
			       health_message = 'ChatGPT subscription reconnected',
			       last_verified_at = clock_timestamp(), updated_at = clock_timestamp()
			 where id = ? and owner_user_id = ? and auth_kind = 'CLOUD_SIWC_OAUTH'
			""", key.ciphertext(), key.iv(), key.last4(), accessExpiresAt, refreshRotatedAt,
			connectionId, ownerUserId) == 1;
	}

	@Override
	public void updateHealth(UUID connectionId, ConnectionHealth health, RunFailureKind error, String message, Instant rateLimitResetAt) {
		db.execute("""
			update shiftwork_runtime.ai_connections
			   set health = ?, last_error_kind = ?, health_message = ?,
			       rate_limit_reset_at = coalesce(cast(? as timestamptz), rate_limit_reset_at),
			       updated_at = clock_timestamp()
			 where id = ? and health <> 'DISABLED'
			""", health.name(), error == null ? null : error.name(), message, rateLimitResetAt, connectionId);
	}

	private void clearDefault(UUID userId, UUID companyId) {
		// Lock the parent even when this is the first default in the scope.
		if (companyId == null) {
			db.fetch("select id from shiftwork_auth.users where id = ? for update", userId);
			db.execute("""
				update shiftwork_runtime.ai_connections set is_default = false, updated_at = now()
				where owner_user_id = ? and scope = 'USER_PERSONAL' and is_default
				""", userId);
		} else {
			db.fetch("select id from shiftwork_company.companies where id = ? for update", companyId);
			db.execute("""
				update shiftwork_runtime.ai_connections set is_default = false, updated_at = now()
				where company_id = ? and scope = 'COMPANY_SHARED_ORG_API' and is_default
				""", companyId);
		}
	}

	@Override
	@Transactional
	public void update(ConnectionSummary c, String label, ProtectedKey key, ConnectionHealth health, Boolean isDefault) {
		if (Boolean.TRUE.equals(isDefault)) clearDefault(c.ownerUserId(), c.companyId());
		db.execute("""
			update shiftwork_runtime.ai_connections set label = coalesce(?, label), health = coalesce(?, health),
			 is_default = coalesce(?, is_default), encrypted_secret = coalesce(?, encrypted_secret),
			 secret_iv = coalesce(?, secret_iv), secret_last4 = coalesce(?, secret_last4), updated_at = now()
			 where id = ?
			""", label, health == null ? null : health.name(), isDefault, key == null ? null : key.ciphertext(),
			key == null ? null : key.iv(), key == null ? null : key.last4(), c.id());
	}

	@Override
	public void delete(UUID id) { db.execute("delete from shiftwork_runtime.ai_connections where id = ?", id); }

	@Override
	public boolean recordVerification(ConnectionSummary observed, ConnectionHealth health, String message, RunFailureKind error) {
		return db.execute("""
			update shiftwork_runtime.ai_connections set last_verified_at = clock_timestamp(), updated_at = clock_timestamp(),
			 health = ?, health_message = ?, last_error_kind = ?
			 where id = ? and health = ? and updated_at = cast(? as timestamptz)
			""", health.name(), message, error == null ? null : error.name(), observed.id(), observed.health().name(),
			observed.updatedAt()) == 1;
	}

	private ConnectionSummary summary(Record row) {
		var provider = row.get("provider", ProviderKind.class);
		var kind = row.get("auth_kind", ConnectionAuthKind.class);
		return new ConnectionSummary(row.get("id", UUID.class), row.get("company_id", UUID.class),
			row.get("owner_user_id", UUID.class), row.get("owner_label", String.class), row.get("label", String.class),
			provider, kind, row.get("scope", ConnectionScope.class), row.get("health", ConnectionHealth.class),
			row.get("secret_last4", String.class), row.get("base_url", String.class), row.get("bound_runner_id", UUID.class),
			row.get("runner_name", String.class), row.get("rate_limit_reset_at", Instant.class),
			row.get("last_verified_at", Instant.class), row.get("last_error_kind", RunFailureKind.class),
			row.get("health_message", String.class), RuntimeCapabilities.forMode(provider, kind),
			row.get("created_at", Instant.class), row.get("updated_at", Instant.class));
	}
}
