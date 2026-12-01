package com.shiftwork.security;

import com.shiftwork.api.ApiException;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.security.CapabilityTokenService.GrantedTool;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class CapabilityTokenServiceTest {
	private final JsonMapper json = JsonMapper.builder().build();
	private final byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
	private final CapabilityTokenService service = new CapabilityTokenService(key, json);

	@Test
	void enforcesBitwiseAndMaskAndRejectsTamperedOrWrongPrincipalTokens() {
		UUID runId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID agentA = UUID.randomUUID();
		UUID agentB = UUID.randomUUID();
		UUID grantId = UUID.randomUUID();
		UUID connId = UUID.randomUUID();

		String metadataOnlyToken = service.mint(runId, companyId, ownerId, agentA, 1,
			List.of(new GrantedTool(grantId, connId, ToolKind.GMAIL_READONLY, "alice@gmail.com",
				ToolCapabilityFlag.GMAIL_READ_METADATA)));

		// Bitwise AND allows GMAIL_READ_METADATA (1), blocks GMAIL_READ_BODY (2)
		var verified = service.verify(metadataOnlyToken, ToolCapabilityFlag.GMAIL_READ_METADATA,
			connId, ownerId, companyId, agentA);
		assertEquals("alice@gmail.com", verified.accountLabel());

		ApiException bodyDenied = assertThrows(ApiException.class, () ->
			service.verify(metadataOnlyToken, ToolCapabilityFlag.GMAIL_READ_BODY, connId, ownerId, companyId, agentA));
		assertEquals(HttpStatus.FORBIDDEN, bodyDenied.status());
		assertEquals("TOOL_ACCESS_DENIED", bodyDenied.code());

		// Wrong agent, owner, company, or connection ID must be rejected
		assertThrows(ApiException.class, () ->
			service.verify(metadataOnlyToken, ToolCapabilityFlag.GMAIL_READ_METADATA, connId, ownerId, companyId, agentB));
		assertThrows(ApiException.class, () ->
			service.verify(metadataOnlyToken, ToolCapabilityFlag.GMAIL_READ_METADATA, connId, UUID.randomUUID(), companyId, agentA));
		assertThrows(ApiException.class, () ->
			service.verify(metadataOnlyToken, ToolCapabilityFlag.GMAIL_READ_METADATA, connId, ownerId, UUID.randomUUID(), agentA));
		assertThrows(ApiException.class, () ->
			service.verify(metadataOnlyToken, ToolCapabilityFlag.GMAIL_READ_METADATA, UUID.randomUUID(), ownerId, companyId, agentA));

		// Tampered signature / payload rejected
		String[] parts = metadataOnlyToken.split("\\.");
		String tamperedPayload = Base64.getUrlEncoder().withoutPadding()
			.encodeToString((new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8) + " ")
				.getBytes(StandardCharsets.UTF_8));
		assertThrows(ApiException.class, () ->
			service.verify(tamperedPayload + "." + parts[1], ToolCapabilityFlag.GMAIL_READ_METADATA,
				connId, ownerId, companyId, agentA));
	}

	@Test
	void rejectsExpiredTokensAndImmediatelyRevokesOnVersionBumpOrConnectionDelete() throws Exception {
		UUID runId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID grantId = UUID.randomUUID();
		UUID connId = UUID.randomUUID();

		String shortLived = service.mint(runId, companyId, ownerId, agentId, 1,
			List.of(new GrantedTool(grantId, connId, ToolKind.GMAIL_READONLY, "alice@gmail.com",
				ToolCapabilityFlag.GMAIL_READ_ALL)), 1L);
		Thread.sleep(1100L);
		assertThrows(ApiException.class, () ->
			service.verify(shortLived, ToolCapabilityFlag.GMAIL_READ_METADATA, connId, ownerId, companyId, agentId));

		String activeToken = service.mint(runId, companyId, ownerId, agentId, 1,
			List.of(new GrantedTool(grantId, connId, ToolKind.GMAIL_READONLY, "alice@gmail.com",
				ToolCapabilityFlag.GMAIL_READ_ALL)));
		assertEquals(connId, service.verify(activeToken, ToolCapabilityFlag.GMAIL_READ_BODY,
			connId, ownerId, companyId, agentId).toolConnectionId());

		// Bump permissions_version in memory -> immediate rejection
		service.evictAgent(agentId, 2);
		assertThrows(ApiException.class, () ->
			service.verify(activeToken, ToolCapabilityFlag.GMAIL_READ_METADATA, connId, ownerId, companyId, agentId));

		// Fresh token with version 2 works, then grant revocation blocks it
		String v2Token = service.mint(runId, companyId, ownerId, agentId, 2,
			List.of(new GrantedTool(grantId, connId, ToolKind.GMAIL_READONLY, "alice@gmail.com",
				ToolCapabilityFlag.GMAIL_READ_ALL)));
		assertEquals(connId, service.verify(v2Token, ToolCapabilityFlag.GMAIL_READ_METADATA,
			connId, ownerId, companyId, agentId).toolConnectionId());

		service.revokeGrant(agentId, grantId, 3);
		assertThrows(ApiException.class, () ->
			service.verify(v2Token, ToolCapabilityFlag.GMAIL_READ_METADATA, connId, ownerId, companyId, agentId));

		// Connection deletion blocks even future version tokens referencing that connection
		String v3Token = service.mint(runId, companyId, ownerId, agentId, 3,
			List.of(new GrantedTool(UUID.randomUUID(), connId, ToolKind.GMAIL_READONLY, "alice@gmail.com",
				ToolCapabilityFlag.GMAIL_READ_ALL)));
		service.revokeConnection(connId, List.of(agentId));
		assertThrows(ApiException.class, () ->
			service.verify(v3Token, ToolCapabilityFlag.GMAIL_READ_METADATA, connId, ownerId, companyId, agentId));
	}
}
