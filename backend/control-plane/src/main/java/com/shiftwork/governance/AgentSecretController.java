package com.shiftwork.governance;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.AgentSecretRepository.SecretSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
class AgentSecretController {

	private final AgentSecretService service;

	AgentSecretController(AgentSecretService service) {
		this.service = service;
	}

	record BindSecretRequest(
		@NotBlank @Size(max = 80) @Pattern(regexp = "[^\\x00]*") String alias,
		@NotBlank @Size(max = 16384) String value) {
		@Override public String toString() { return "BindSecretRequest[alias=" + alias + "]"; }
	}

	@GetMapping({"/api/agents/{agentId}/secrets", "/api/companies/{companyId}/agents/{agentId}/secrets"})
	List<SecretSummary> list(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId) {
		return service.list(user, companyId, agentId);
	}

	@RequestMapping(
		value = {"/api/agents/{agentId}/secrets", "/api/companies/{companyId}/agents/{agentId}/secrets"},
		method = {RequestMethod.POST, RequestMethod.PUT})
	SecretSummary bind(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@Valid @RequestBody BindSecretRequest request) {
		return service.bind(user, companyId, agentId, request.alias(), request.value());
	}

	@DeleteMapping({"/api/agents/{agentId}/secrets/{secretId}", "/api/companies/{companyId}/agents/{agentId}/secrets/{secretId}"})
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@PathVariable UUID secretId) {
		service.delete(user, companyId, agentId, secretId);
	}
}
