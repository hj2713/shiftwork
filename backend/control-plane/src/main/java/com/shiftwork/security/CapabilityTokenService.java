package com.shiftwork.security;

import com.shiftwork.api.ApiException;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.domain.ToolKind;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class CapabilityTokenService {
	private static final String HMAC_ALG = "HmacSHA256";
	private static final long DEFAULT_TTL_SECONDS = 900L;

	private final byte[] signingKey;
	private final JsonMapper json;
	private final ConcurrentHashMap<AgentCacheKey, List<GrantedTool>> grantsCache = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, Integer> minAgentVersion = new ConcurrentHashMap<>();
	private final Set<UUID> revokedGrants = ConcurrentHashMap.newKeySet();
	private final Set<UUID> revokedConnections = ConcurrentHashMap.newKeySet();

	public record AgentCacheKey(UUID agentId, int permissionsVersion) {}

	public record GrantedTool(
		UUID grantId,
		UUID toolConnectionId,
		ToolKind toolKind,
		String accountLabel,
		long capabilityMask
	) {}

	public record TokenPayload(
		UUID jti,
		UUID runId,
		UUID companyId,
		UUID ownerUserId,
		UUID agentId,
		int permissionsVersion,
		long expEpochSec,
		List<GrantedTool> grants
	) {}

	public record VerifiedToolAccess(
		UUID runId,
		UUID companyId,
		UUID ownerUserId,
		UUID agentId,
		UUID grantId,
		UUID toolConnectionId,
		ToolKind toolKind,
		String accountLabel,
		long capabilityMask
	) {}

	public record VerifiedAgentRunAccess(
		UUID runId,
		UUID companyId,
		UUID ownerUserId,
		UUID agentId,
		int permissionsVersion
	) {}

	public record PreviewTokenPayload(
		UUID companyId,
		UUID runId,
		UUID userId,
		String refOrBranch,
		String entryPath,
		long expEpochSec
	) {}

	@Autowired
	public CapabilityTokenService(
		@Value("${shiftwork.capability-signing-key:}") String encodedKey,
		Environment env,
		JsonMapper json
	) {
		this(resolveSigningKey(encodedKey, env != null && env.acceptsProfiles(Profiles.of("prod", "production"))), json);
	}

	CapabilityTokenService(byte[] signingKey, JsonMapper json) {
		if (signingKey == null || signingKey.length < 32) {
			throw new IllegalArgumentException("Capability signing key must be at least 32 bytes");
		}
		this.signingKey = signingKey.clone();
		this.json = json;
	}

	private static byte[] resolveSigningKey(String encodedKey, boolean prodProfile) {
		if (encodedKey == null || encodedKey.isBlank()) {
			if (prodProfile) {
				throw new IllegalStateException("SHIFTWORK_CAPABILITY_SIGNING_KEY is required in prod/production profiles");
			}
			byte[] ephemeral = new byte[32];
			new SecureRandom().nextBytes(ephemeral);
			return ephemeral;
		}
		byte[] decoded = Base64.getDecoder().decode(encodedKey.strip());
		if (decoded.length != 32) {
			throw new IllegalArgumentException("SHIFTWORK_CAPABILITY_SIGNING_KEY must encode a 32-byte key");
		}
		return decoded;
	}

	public List<GrantedTool> getCachedGrants(UUID agentId, int permissionsVersion) {
		return grantsCache.get(new AgentCacheKey(agentId, permissionsVersion));
	}

	public void cacheGrants(UUID agentId, int permissionsVersion, List<GrantedTool> grants) {
		grantsCache.keySet().removeIf(k -> k.agentId().equals(agentId) && k.permissionsVersion() < permissionsVersion);
		grantsCache.put(new AgentCacheKey(agentId, permissionsVersion), grants == null ? List.of() : List.copyOf(grants));
		minAgentVersion.merge(agentId, permissionsVersion, Math::max);
	}

	public void evictAgent(UUID agentId, int newMinVersion) {
		grantsCache.keySet().removeIf(k -> k.agentId().equals(agentId) && k.permissionsVersion() < newMinVersion);
		minAgentVersion.merge(agentId, newMinVersion, Math::max);
	}

	public void revokeGrant(UUID agentId, UUID grantId, int bumpedMinVersion) {
		if (grantId != null) {
			revokedGrants.add(grantId);
		}
		if (agentId != null) {
			evictAgent(agentId, bumpedMinVersion);
		}
	}

	public void revokeConnection(UUID toolConnectionId, List<UUID> affectedAgentIds) {
		if (toolConnectionId != null) {
			revokedConnections.add(toolConnectionId);
		}
		if (affectedAgentIds != null) {
			for (UUID agentId : affectedAgentIds) {
				grantsCache.keySet().removeIf(k -> k.agentId().equals(agentId));
				minAgentVersion.compute(agentId, (id, current) -> current == null ? 2 : current + 1);
			}
		}
	}

	public String mint(UUID runId, UUID companyId, UUID ownerUserId, UUID agentId, int permissionsVersion,
		List<GrantedTool> grants) {
		return mint(runId, companyId, ownerUserId, agentId, permissionsVersion, grants, DEFAULT_TTL_SECONDS);
	}

	public String mint(UUID runId, UUID companyId, UUID ownerUserId, UUID agentId, int permissionsVersion,
		List<GrantedTool> grants, long ttlSeconds) {
		long exp = Instant.now().getEpochSecond() + Math.max(1L, ttlSeconds);
		var payload = new TokenPayload(UUID.randomUUID(), runId, companyId, ownerUserId, agentId,
			permissionsVersion, exp, grants == null ? List.of() : List.copyOf(grants));
		String encodedPayload = Base64.getUrlEncoder().withoutPadding()
			.encodeToString(json.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));
		String sig = sign(encodedPayload);
		return encodedPayload + "." + sig;
	}

	public VerifiedToolAccess verify(String token, long requiredCapabilityBit, UUID toolConnectionId,
		UUID expectedOwnerUserId) {
		return verify(token, requiredCapabilityBit, toolConnectionId, expectedOwnerUserId, null, null);
	}

	public VerifiedToolAccess verify(String token, long requiredCapabilityBit, UUID toolConnectionId,
		UUID expectedOwnerUserId, UUID expectedCompanyId, UUID expectedAgentId) {
		if (token == null || token.isBlank() || toolConnectionId == null || expectedOwnerUserId == null) {
			throw denied("Tool capability token is missing or invalid.");
		}
		int dot = token.indexOf('.');
		if (dot <= 0 || dot == token.length() - 1 || token.indexOf('.', dot + 1) >= 0) {
			throw denied("Malformed capability token.");
		}
		String encodedPayload = token.substring(0, dot);
		String providedSig = token.substring(dot + 1);
		String expectedSig = sign(encodedPayload);
		if (!MessageDigest.isEqual(
			expectedSig.getBytes(StandardCharsets.UTF_8),
			providedSig.getBytes(StandardCharsets.UTF_8))) {
			throw denied("Invalid capability token signature.");
		}
		TokenPayload payload;
		try {
			byte[] raw = Base64.getUrlDecoder().decode(encodedPayload);
			payload = json.readValue(new String(raw, StandardCharsets.UTF_8), TokenPayload.class);
		} catch (RuntimeException ex) {
			throw denied("Unreadable capability token.");
		}
		if (payload.expEpochSec() <= Instant.now().getEpochSecond()) {
			throw denied("Capability token expired.");
		}
		if (!expectedOwnerUserId.equals(payload.ownerUserId())) {
			throw denied("Capability token owner mismatch.");
		}
		if (expectedCompanyId != null && !expectedCompanyId.equals(payload.companyId())) {
			throw denied("Capability token company mismatch.");
		}
		if (expectedAgentId != null && !expectedAgentId.equals(payload.agentId())) {
			throw denied("Capability token agent mismatch.");
		}
		if (revokedConnections.contains(toolConnectionId)) {
			throw denied("Tool connection has been revoked.");
		}
		int minVersion = minAgentVersion.getOrDefault(payload.agentId(), 0);
		if (payload.permissionsVersion() < minVersion) {
			throw denied("Agent tool permissions were updated; capability token revoked.");
		}
		GrantedTool match = null;
		if (payload.grants() != null) {
			for (GrantedTool g : payload.grants()) {
				if (toolConnectionId.equals(g.toolConnectionId())) {
					match = g;
					break;
				}
			}
		}
		if (match == null || revokedGrants.contains(match.grantId())) {
			throw denied("Agent is not authorized to use this tool connection.");
		}
		if (!ToolCapabilityFlag.hasCapability(match.capabilityMask(), requiredCapabilityBit)) {
			throw denied("Agent lacks required tool capability level.");
		}
		return new VerifiedToolAccess(payload.runId(), payload.companyId(), payload.ownerUserId(),
			payload.agentId(), match.grantId(), match.toolConnectionId(), match.toolKind(),
			match.accountLabel(), match.capabilityMask());
	}

	public VerifiedAgentRunAccess verifyAgentRunToken(String token, UUID expectedCompanyId) {
		TokenPayload payload = decodeAndValidateSignature(token);
		if (payload.runId() == null || payload.companyId() == null
			|| payload.ownerUserId() == null || payload.agentId() == null) {
			throw denied("Capability token is missing run or agent identity claims.");
		}
		if (expectedCompanyId != null && !expectedCompanyId.equals(payload.companyId())) {
			throw denied("Capability token company mismatch.");
		}
		return new VerifiedAgentRunAccess(
			payload.runId(), payload.companyId(), payload.ownerUserId(),
			payload.agentId(), payload.permissionsVersion());
	}

	public String mintPreviewToken(
		UUID companyId,
		UUID runId,
		UUID userId,
		String refOrBranch,
		String entryPath,
		long ttlSeconds
	) {
		long effectiveTtl = Math.max(30L, Math.min(ttlSeconds, 3600L));
		long exp = Instant.now().getEpochSecond() + effectiveTtl;
		PreviewTokenPayload payload = new PreviewTokenPayload(companyId, runId, userId, refOrBranch, entryPath, exp);
		String encodedPayload = Base64.getUrlEncoder().withoutPadding()
			.encodeToString(json.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));
		String signature = sign("preview:" + encodedPayload);
		return encodedPayload + "." + signature;
	}

	public PreviewTokenPayload verifyPreviewToken(UUID expectedRunId, String token) {
		if (token == null || token.isBlank()) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PREVIEW_TOKEN", "Preview token is missing.");
		}
		int dot = token.indexOf('.');
		if (dot <= 0 || dot == token.length() - 1 || token.indexOf('.', dot + 1) >= 0) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PREVIEW_TOKEN", "Malformed preview token.");
		}
		String encodedPayload = token.substring(0, dot);
		String providedSig = token.substring(dot + 1);
		String expectedSig = sign("preview:" + encodedPayload);
		if (!MessageDigest.isEqual(
			expectedSig.getBytes(StandardCharsets.UTF_8),
			providedSig.getBytes(StandardCharsets.UTF_8))) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PREVIEW_TOKEN", "Invalid preview token signature.");
		}
		PreviewTokenPayload payload;
		try {
			byte[] raw = Base64.getUrlDecoder().decode(encodedPayload);
			payload = json.readValue(new String(raw, StandardCharsets.UTF_8), PreviewTokenPayload.class);
		} catch (RuntimeException ex) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PREVIEW_TOKEN", "Unreadable preview token.");
		}
		if (payload.runId() == null || !payload.runId().equals(expectedRunId)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "PREVIEW_TOKEN_RUN_MISMATCH", "Preview token does not match run.");
		}
		if (payload.expEpochSec() <= Instant.now().getEpochSecond()) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "PREVIEW_TOKEN_EXPIRED", "Preview session expired; refresh preview.");
		}
		return payload;
	}

	private TokenPayload decodeAndValidateSignature(String token) {
		if (token == null || token.isBlank()) {
			throw denied("Tool capability token is missing or invalid.");
		}
		int dot = token.indexOf('.');
		if (dot <= 0 || dot == token.length() - 1 || token.indexOf('.', dot + 1) >= 0) {
			throw denied("Malformed capability token.");
		}
		String encodedPayload = token.substring(0, dot);
		String providedSig = token.substring(dot + 1);
		String expectedSig = sign(encodedPayload);
		if (!MessageDigest.isEqual(
			expectedSig.getBytes(StandardCharsets.UTF_8),
			providedSig.getBytes(StandardCharsets.UTF_8))) {
			throw denied("Invalid capability token signature.");
		}
		TokenPayload payload;
		try {
			byte[] raw = Base64.getUrlDecoder().decode(encodedPayload);
			payload = json.readValue(new String(raw, StandardCharsets.UTF_8), TokenPayload.class);
		} catch (RuntimeException ex) {
			throw denied("Unreadable capability token.");
		}
		if (payload.expEpochSec() <= Instant.now().getEpochSecond()) {
			throw denied("Capability token expired.");
		}
		int minVersion = minAgentVersion.getOrDefault(payload.agentId(), 0);
		if (payload.permissionsVersion() < minVersion) {
			throw denied("Agent tool permissions were updated; capability token revoked.");
		}
		return payload;
	}

	private String sign(String data) {
		try {
			Mac mac = Mac.getInstance(HMAC_ALG);
			mac.init(new SecretKeySpec(signingKey, HMAC_ALG));
			byte[] sig = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("Failed to sign capability token", ex);
		}
	}

	private static ApiException denied(String message) {
		return new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED", message);
	}
}
