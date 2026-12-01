package com.shiftwork.tools;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.ChatModels.AgentToolGrantView;
import com.shiftwork.domain.ChatModels.ToolConnectionSummary;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}")
class ToolConnectionController {
	private final ToolGrantService grants;
	private final GoogleGmailOAuthService gmailOAuth;

	ToolConnectionController(ToolGrantService grants, GoogleGmailOAuthService gmailOAuth) {
		this.grants = grants;
		this.gmailOAuth = gmailOAuth;
	}

	record GmailAvailableResponse(boolean configured) {}
	record StartGmailRequest(@Size(max = 255) String returnOrigin) {}
	record StartGmailResponse(String authorizeUrl) {}
	record UpsertGrantRequest(@NotNull UUID toolConnectionId, long capabilityMask) {}

	@GetMapping("/tools/gmail/available")
	GmailAvailableResponse gmailAvailable(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		grants.resolveCompanyOwner(user, companyId);
		return new GmailAvailableResponse(gmailOAuth.isAvailable());
	}

	@PostMapping("/tools/gmail/start")
	StartGmailResponse startGmailOAuth(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody(required = false) StartGmailRequest input, HttpServletRequest request) {
		String returnOrigin = input == null ? null : input.returnOrigin();
		String authorizeUrl = gmailOAuth.startAuthorization(user, companyId, returnOrigin,
			GoogleGmailOAuthController.requestOrigin(request));
		return new StartGmailResponse(authorizeUrl);
	}

	@GetMapping("/tools/connections")
	List<ToolConnectionSummary> listToolConnections(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId) {
		return grants.listMyConnections(user, companyId);
	}

	@DeleteMapping("/tools/connections/{toolConnectionId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deleteToolConnection(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID toolConnectionId) {
		grants.deleteMyConnection(user, companyId, toolConnectionId);
	}

	@GetMapping("/agents/{agentId}/tool-grants")
	List<AgentToolGrantView> listAgentToolGrants(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID agentId) {
		return grants.listAgentGrants(user, companyId, agentId);
	}

	@PutMapping("/agents/{agentId}/tool-grants")
	AgentToolGrantView upsertAgentToolGrant(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID agentId,
		@Valid @RequestBody UpsertGrantRequest input) {
		return grants.upsertAgentGrant(user, companyId, agentId, input.toolConnectionId(), input.capabilityMask());
	}

	@DeleteMapping("/agents/{agentId}/tool-grants/{grantId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deleteAgentToolGrant(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID agentId, @PathVariable UUID grantId) {
		grants.deleteAgentGrant(user, companyId, agentId, grantId);
	}
}
