package com.shiftwork.security;

import java.util.UUID;

/**
 * Authenticated identity extracted from a D-129 capability token for agent-callable tool endpoints.
 */
public record AgentToolPrincipal(
	UUID runId,
	UUID companyId,
	UUID ownerUserId,
	UUID agentId
) {}
