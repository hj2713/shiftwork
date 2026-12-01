package com.shiftwork.agent;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.connection.ProviderConnectionResolverService;
import com.shiftwork.domain.*;
import com.shiftwork.domain.AgentProfile.Instruction;
import com.shiftwork.domain.AgentProfile.InstructionRevision;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@RestController
@RequestMapping("/api/companies/{companyId}/agents")
class AgentController {
	private final AgentService agents;
	private final ProviderConnectionResolverService resolver;
	AgentController(AgentService agents, ProviderConnectionResolverService resolver) { this.agents=agents; this.resolver=resolver; }

	record AgentDto(UUID id, UUID companyId, UUID responsibleUserId, String responsibleUserLabel, UUID reportsToAgentId,
		String reportsToAgentName, boolean isLead, List<String> enabledCapabilities, @JsonUnwrapped AgentSettings settings,
		Instant createdAt, Instant updatedAt) {
		static AgentDto from(AgentProfile agent) {
			var s=agent.settings();
			var p=s.permissions();
			var capabilities=new ArrayList<>(List.of("READ_DOCS"));
			if (p.canPublishDocs()) capabilities.add("PUBLISH_DOCS");
			if (p.canEditDocs()) capabilities.add("EDIT_DOCS");
			if (p.taskCreationMode() == TaskCreationMode.PROPOSE_APPROVAL) {
				capabilities.add("CREATE_SUBTASKS");
				capabilities.add("PROPOSE_TASKS");
			} else if (p.canCreateTasks()) {
				capabilities.add("CREATE_SUBTASKS");
			}
			if (p.canWebSearch()) capabilities.add("WEB_SEARCH");
			return new AgentDto(agent.id(),agent.companyId(),agent.responsibleUserId(),agent.responsibleUserLabel(),
				agent.reportsToAgentId(),agent.reportsToAgentName(),s.roleType()==AgentSettings.Role.LEAD,capabilities,s,
				agent.createdAt(),agent.updatedAt());
		}
	}

	@GetMapping
	List<AgentDto> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@RequestParam(required=false) AgentStatus status) {
		return agents.list(user,companyId,status).stream().map(AgentDto::from).toList();
	}

	@PostMapping
	ResponseEntity<AgentDto> create(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @RequestBody ObjectNode input) {
		var agent=agents.create(user,companyId,input);
		return ResponseEntity.created(URI.create("/api/companies/"+companyId+"/agents/"+agent.id())).body(AgentDto.from(agent));
	}

	@GetMapping("/{id}")
	AgentDto get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID id) {
		return AgentDto.from(agents.get(user,companyId,id));
	}

	@PatchMapping("/{id}")
	AgentDto update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID id,
		@RequestBody ObjectNode input) { return AgentDto.from(agents.update(user,companyId,id,input)); }

	@PostMapping("/{id}/pause")
	AgentDto pause(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID id) {
		return update(user,companyId,id,JsonNodeFactory.instance.objectNode().put("status","PAUSED"));
	}
	@PostMapping("/{id}/resume")
	AgentDto resume(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID id) {
		return update(user,companyId,id,JsonNodeFactory.instance.objectNode().put("status","ACTIVE"));
	}

	@GetMapping("/{id}/effective-connection")
	ProviderConnectionResolver.EffectiveConnectionResolution effective(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID id, @RequestParam(required=false) UUID runOverrideConnectionId) {
		return resolver.inspect(agents.get(user,companyId,id),runOverrideConnectionId,true);
	}

	record FileInput(@Size(max=120) @Pattern(regexp="[^\\x00]*") String filename,
		@Size(max=262144) @Pattern(regexp="[^\\x00]*") String content, Boolean isRoot) {}

	@GetMapping("/{id}/instructions")
	List<Instruction> files(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID id) {
		return agents.instructions(user,companyId,id);
	}
	@PostMapping("/{id}/instructions")
	@ResponseStatus(HttpStatus.CREATED)
	Instruction createFile(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable UUID companyId,@PathVariable UUID id,
		@Valid @RequestBody FileInput input) {
		return agents.saveFile(user,companyId,id,null,input.filename(),input.content(),input.isRoot(),AgentService.FileMode.CREATE);
	}
	@PutMapping("/{id}/instructions")
	Instruction upsert(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable UUID companyId,@PathVariable UUID id,
		@Valid @RequestBody FileInput input) {
		return agents.saveFile(user,companyId,id,null,input.filename(),input.content(),input.isRoot(),AgentService.FileMode.UPSERT);
	}
	@RequestMapping(value="/{id}/instructions/{fileId}",method={RequestMethod.PUT,RequestMethod.PATCH})
	Instruction edit(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable UUID companyId,@PathVariable UUID id,@PathVariable UUID fileId,
		@Valid @RequestBody FileInput input) {
		return agents.saveFile(user,companyId,id,fileId,input.filename(),input.content(),input.isRoot(),AgentService.FileMode.EDIT);
	}
	@DeleteMapping("/{id}/instructions/{fileId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable UUID companyId,@PathVariable UUID id,@PathVariable UUID fileId) {
		agents.deleteFile(user,companyId,id,fileId);
	}

	@GetMapping("/{id}/instructions/{fileId}/revisions")
	List<InstructionRevision> instructionRevisions(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID id, @PathVariable UUID fileId) {
		return agents.instructionRevisions(user, companyId, id, fileId);
	}

	@PostMapping("/{id}/instructions/{fileId}/restore/{revisionId}")
	Instruction restoreInstruction(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID id, @PathVariable UUID fileId, @PathVariable UUID revisionId) {
		return agents.restoreInstructionRevision(user, companyId, id, fileId, revisionId);
	}
}
