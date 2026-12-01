package com.shiftwork.security;

import com.shiftwork.api.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates D-129 capability-token calls against {@code /api/agent-tools/**}.
 */
final class AgentCapabilityTokenAuthenticationFilter extends OncePerRequestFilter {

	private static final String CAPABILITY_HEADER = "X-Shiftwork-Capability-Token";
	private final CapabilityTokenService capabilityTokens;

	AgentCapabilityTokenAuthenticationFilter(CapabilityTokenService capabilityTokens) {
		this.capabilityTokens = capabilityTokens;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
		throws ServletException, IOException {
		String token = extractToken(request);
		if (token != null) {
			try {
				var verified = capabilityTokens.verifyAgentRunToken(token, null);
				var principal = new AgentToolPrincipal(
					verified.runId(), verified.companyId(), verified.ownerUserId(), verified.agentId());
				var context = SecurityContextHolder.createEmptyContext();
				context.setAuthentication(new PreAuthenticatedAuthenticationToken(principal, null,
					List.of(new SimpleGrantedAuthority("ROLE_SHIFTWORK_AGENT_TOOL"))));
				SecurityContextHolder.setContext(context);
			} catch (ApiException ex) {
				response.setStatus(ex.status().value());
				response.setContentType(MediaType.APPLICATION_JSON_VALUE);
				response.setCharacterEncoding(StandardCharsets.UTF_8.name());
				String safeMsg = ex.getMessage() == null ? "Access denied" : ex.getMessage().replace("\"", "'");
				response.getWriter().write("{\"code\":\"" + ex.code() + "\",\"message\":\"" + safeMsg + "\"}");
				return;
			}
		}
		chain.doFilter(request, response);
	}

	private static String extractToken(HttpServletRequest request) {
		String explicit = request.getHeader(CAPABILITY_HEADER);
		if (explicit != null && !explicit.isBlank()) {
			return explicit.strip();
		}
		String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
			String candidate = auth.substring(7).strip();
			return candidate.isEmpty() ? null : candidate;
		}
		return null;
	}
}
