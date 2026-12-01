package com.shiftwork.governance;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.AgentMemoryRepository.MemoryEntry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
class AgentMemoryController {

	private final AgentMemoryService service;

	AgentMemoryController(AgentMemoryService service) {
		this.service = service;
	}

	record UpsertMemoryRequest(
		@NotBlank @Size(max = 120) @Pattern(regexp = "[^\\x00]*") String memoryKey,
		@NotNull @Size(max = 65536) @Pattern(regexp = "[^\\x00]*") String content) {}

	record PutValueRequest(
		@NotNull @Size(max = 65536) @Pattern(regexp = "[^\\x00]*") String content) {}

	@GetMapping({"/api/agents/{agentId}/memory", "/api/companies/{companyId}/agents/{agentId}/memory"})
	List<MemoryEntry> list(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId) {
		return service.list(user, companyId, agentId);
	}

	@PutMapping({"/api/agents/{agentId}/memory", "/api/companies/{companyId}/agents/{agentId}/memory"})
	MemoryEntry upsert(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@Valid @RequestBody UpsertMemoryRequest request) {
		return service.upsert(user, companyId, agentId, request.memoryKey(), request.content());
	}

	@PutMapping({"/api/agents/{agentId}/memory/{memoryKey}", "/api/companies/{companyId}/agents/{agentId}/memory/{memoryKey}"})
	MemoryEntry upsertByPath(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@PathVariable String memoryKey,
		@Valid @RequestBody PutValueRequest request) {
		return service.upsert(user, companyId, agentId, memoryKey, request.content());
	}

	@DeleteMapping({"/api/agents/{agentId}/memory", "/api/companies/{companyId}/agents/{agentId}/memory"})
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deleteByQuery(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@RequestParam(required = false) String memoryKey,
		@RequestParam(required = false) String key) {
		String targetKey = memoryKey != null ? memoryKey : key;
		service.delete(user, companyId, agentId, targetKey);
	}

	@DeleteMapping({"/api/agents/{agentId}/memory/entries/{entryId}", "/api/companies/{companyId}/agents/{agentId}/memory/entries/{entryId}"})
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deleteById(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@PathVariable UUID entryId) {
		service.deleteById(user, companyId, agentId, entryId);
	}

	@DeleteMapping({"/api/agents/{agentId}/memory/{memoryKey}", "/api/companies/{companyId}/agents/{agentId}/memory/{memoryKey}"})
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@PathVariable String memoryKey) {
		service.delete(user, companyId, agentId, memoryKey);
	}
}
