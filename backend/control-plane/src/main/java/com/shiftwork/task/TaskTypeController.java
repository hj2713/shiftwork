package com.shiftwork.task;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.TaskFieldRequiredAt;
import com.shiftwork.domain.TaskPhase4Models.TaskFieldSchemaEntry;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import com.shiftwork.domain.TaskReviewPolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}/task-types")
class TaskTypeController {

	private final TaskTypeService service;

	TaskTypeController(TaskTypeService service) {
		this.service = service;
	}

	record CreateTaskTypeRequest(
		@NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9_]+") String key,
		@NotBlank @Size(max = 120) @Pattern(regexp = "[^\\x00]*") String name,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String description,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String icon,
		@Size(max = 40) List<@Valid TaskFieldSchemaEntry> fieldSchema,
		Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy,
		Boolean isDefault
	) {}

	record UpdateTaskTypeRequest(
		@Size(max = 120) @Pattern(regexp = "[^\\x00]*") String name,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String description,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String icon,
		@Size(max = 40) List<@Valid TaskFieldSchemaEntry> fieldSchema,
		Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy,
		Boolean isDefault,
		Boolean archived
	) {}

	@GetMapping
	List<TaskTypeDefinition> list(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(defaultValue = "false") boolean includeArchived
	) {
		return service.list(user, companyId, includeArchived);
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	TaskTypeDefinition create(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody CreateTaskTypeRequest body
	) {
		return service.create(
			user, companyId, body.key(), body.name(), body.description(), body.icon(),
			body.fieldSchema(), body.coreFieldRules(), body.reviewPolicy(), body.isDefault());
	}

	@PatchMapping("/{typeId}")
	TaskTypeDefinition update(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID typeId,
		@Valid @RequestBody UpdateTaskTypeRequest body
	) {
		return service.update(
			user, companyId, typeId, body.name(), body.description(), body.icon(),
			body.fieldSchema(), body.coreFieldRules(), body.reviewPolicy(), body.isDefault(), body.archived());
	}
}
