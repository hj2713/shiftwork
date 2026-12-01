package com.shiftwork.task;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.TaskModels.TaskLabel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}/task-labels")
class TaskLabelController {
	private final TaskService tasks;

	TaskLabelController(TaskService tasks) {
		this.tasks = tasks;
	}

	record CreateLabel(
		@NotBlank @Size(max = 60) @Pattern(regexp = "[^\\x00]*") String name,
		@Size(max = 32) @Pattern(regexp = "[^\\x00]*") String color
	) {}

	record UpdateLabel(
		@Size(max = 60) @Pattern(regexp = "[^\\x00]*") String name,
		@Size(max = 32) @Pattern(regexp = "[^\\x00]*") String color
	) {}

	@GetMapping
	List<TaskLabel> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return tasks.listLabels(user, companyId);
	}

	@PostMapping
	ResponseEntity<TaskLabel> create(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody CreateLabel input) {
		TaskLabel created = tasks.createLabel(user, companyId, input.name(), input.color());
		return ResponseEntity.created(URI.create("/api/companies/" + companyId + "/task-labels/" + created.id()))
			.body(created);
	}

	@PatchMapping("/{labelId}")
	TaskLabel update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID labelId, @Valid @RequestBody UpdateLabel input) {
		return tasks.updateLabel(user, companyId, labelId, input.name(), input.color());
	}

	@DeleteMapping("/{labelId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID labelId) {
		tasks.deleteLabel(user, companyId, labelId);
	}
}
