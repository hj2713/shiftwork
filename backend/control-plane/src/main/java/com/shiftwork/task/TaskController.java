package com.shiftwork.task;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.TaskRepository.Changes;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.SourceChat;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.domain.TaskPriority;
import com.shiftwork.domain.TaskStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.node.ObjectNode;

@RestController
@RequestMapping("/api/companies/{companyId}/tasks")
class TaskController {
	private final TaskService tasks;

	TaskController(TaskService tasks) {
		this.tasks = tasks;
	}

	record Create(@NotBlank @Size(max = 240) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 4000) @Pattern(regexp = "[^\\x00]*") String description,
		TaskPriority priority, UUID assignedAgentId, UUID overrideConnectionId, Instant dueAt,
		@Size(max = 20) List<@NotNull UUID> linkedDocIds) {}

	record TaskDetail(@JsonUnwrapped Summary summary, String description, String goalSnapshot, List<UUID> linkedDocIds,
		String latestReportText, UUID latestReportRunId, String latestReportSource, String createdByLabel,
		Instant createdAt, UUID overrideConnectionId, Instant dueAt, SourceChat sourceChat) {
		static TaskDetail from(Detail detail) {
			return new TaskDetail(detail.summary(), detail.description(), detail.goalSnapshot(), detail.linkedDocIds(),
				detail.latestReportText(), detail.latestReportRunId(), detail.latestReportSource(), detail.createdByLabel(),
				detail.createdAt(), detail.overrideConnectionId(), detail.dueAt(), detail.sourceChat());
		}
	}

	record Patch(ObjectNode fields) {
		private static final Set<String> SUPPORTED = Set.of("title", "description", "status", "priority",
			"assignedAgentId", "overrideConnectionId", "dueAt", "linkedDocIds");

		Patch {
			if (!SUPPORTED.containsAll(fields.propertyNames())) throw invalid();
		}

		Changes apply(Detail old) {
			try {
				String title = text("title", old.summary().title(), 240);
				String description = text("description", old.description(), 4000);
				var status = required("status", old.summary().status(), TaskStatus::valueOf);
				var priority = required("priority", old.summary().priority(), TaskPriority::valueOf);
				if (title == null || title.isBlank()) throw invalid();
				return new Changes(title.strip(), description, status, priority,
					parse("assignedAgentId", old.summary().assignedAgentId(), UUID::fromString),
					parse("overrideConnectionId", old.overrideConnectionId(), UUID::fromString),
					parse("dueAt", old.dueAt(), Instant::parse), documentLinks());
			} catch (IllegalArgumentException | java.time.DateTimeException ex) {
				throw invalid();
			}
		}

		private List<UUID> documentLinks() {
			var links = fields.get("linkedDocIds");
			if (links == null) return null;
			if (!links.isArray() || links.size() > 20) throw invalid();
			var ids = new ArrayList<UUID>(links.size());
			for (var link : links) {
				if (!link.isString()) throw invalid();
				UUID id = UUID.fromString(link.asString());
				if (!id.toString().equalsIgnoreCase(link.asString())) throw invalid();
				ids.add(id);
			}
			return ids;
		}

		private <T> T parse(String key, T fallback, java.util.function.Function<String, T> parser) {
			String value = text(key, null, 240);
			return !fields.has(key) ? fallback : value == null ? null : parser.apply(value);
		}

		private <T> T required(String key, T fallback, java.util.function.Function<String, T> parser) {
			T value = parse(key, fallback, parser);
			if (value == null) throw invalid();
			return value;
		}

		private String text(String key, String fallback, int max) {
			var value = fields.get(key);
			if (value == null) return fallback;
			if (value.isNull()) return null;
			if (!value.isString() || value.asString().length() > max || value.asString().indexOf(0) >= 0) throw invalid();
			return value.asString();
		}

		private static ApiException invalid() {
			return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid task fields");
		}
	}

	@GetMapping
	List<Summary> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@RequestParam(required = false) TaskStatus status, @RequestParam(required = false) UUID agentId) {
		return tasks.list(user, companyId, status, agentId);
	}

	@PostMapping
	ResponseEntity<TaskDetail> create(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody Create input) {
		var values = new Changes(input.title().strip(), input.description(), TaskStatus.TODO,
			input.priority() == null ? TaskPriority.MEDIUM : input.priority(), input.assignedAgentId(),
			input.overrideConnectionId(), input.dueAt(), input.linkedDocIds() == null ? List.of() : input.linkedDocIds());
		var saved = tasks.create(user, companyId, values);
		return ResponseEntity.created(URI.create("/api/companies/" + companyId + "/tasks/" + saved.summary().id()))
			.body(TaskDetail.from(saved));
	}

	@GetMapping("/{taskId}")
	TaskDetail get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID taskId) {
		return TaskDetail.from(tasks.get(user, companyId, taskId));
	}

	@PatchMapping("/{taskId}")
	TaskDetail update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID taskId,
		@RequestBody ObjectNode input) {
		return TaskDetail.from(tasks.update(user, companyId, taskId, new Patch(input)));
	}
}
