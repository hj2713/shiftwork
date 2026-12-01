package com.shiftwork.tool.tasks;

import com.shiftwork.tool.core.ToolAdapter.ToolParameter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Canonical MCP / function-calling tool definitions for Shiftwork company task tools
 * exposed to connected agents over D-129 capability-scoped endpoints.
 */
public final class ShiftworkTaskToolCatalog {

	private ShiftworkTaskToolCatalog() {}

	public record TaskToolSpec(
		String name,
		String mcpAlias,
		String description,
		String httpMethod,
		String pathTemplate,
		List<ToolParameter> parameters
	) {
		public Map<String, Object> toMcpInputSchema() {
			Map<String, Object> props = new LinkedHashMap<>();
			List<String> req = new java.util.ArrayList<>();
			for (ToolParameter p : parameters) {
				props.put(p.name(), Map.of("type", p.type(), "description", p.description()));
				if (p.required()) req.add(p.name());
			}
			Map<String, Object> schema = new LinkedHashMap<>();
			schema.put("type", "object");
			schema.put("properties", props);
			if (!req.isEmpty()) schema.put("required", List.copyOf(req));
			return schema;
		}
	}

	private static final List<TaskToolSpec> SPECS = List.of(
		new TaskToolSpec(
			"tasks_list_ready",
			"shiftwork_tasks_list_ready",
			"List unblocked TODO tasks that are ready to assign or start immediately, ordered by priority and due date.",
			"GET",
			"/api/agent-tools/companies/{companyId}/tasks/ready",
			List.of(
				new ToolParameter("limit", "integer", "Max tasks to return (1..100, default 25).", false),
				new ToolParameter("unassignedOnly", "boolean", "If true, return only unassigned ready tasks.", false),
				new ToolParameter("mineOnly", "boolean", "If true, return only ready tasks assigned to the calling agent.", false)
			)
		),
		new TaskToolSpec(
			"task_get_context",
			"shiftwork_task_get_context",
			"Fetch compact execution context for a task: metadata, frozen acceptance contract, dependencies, pending clarifications, and recent blackboard messages.",
			"GET",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}/context",
			List.of(
				new ToolParameter("taskId", "string", "UUID of the target task within the caller's company.", true)
			)
		),
		new TaskToolSpec(
			"task_create",
			"shiftwork_create_subtask",
			"Create a task or subtask (or propose one for approval when configured as PROPOSE_APPROVAL), subject to depth flattening, quotas, duplicate-title check, and delegation cycle checks.",
			"POST",
			"/api/agent-tools/companies/{companyId}/tasks",
			List.of(
				new ToolParameter("title", "string", "Clear action-oriented task title (max 240 chars).", true),
				new ToolParameter("description", "string", "Detailed context or instructions (max 4000 chars).", false),
				new ToolParameter("priority", "string", "LOW | MEDIUM | HIGH | URGENT.", false),
				new ToolParameter("parentTaskId", "string", "Optional parent task UUID to create a subtask.", false),
				new ToolParameter("assignedAgentId", "string", "Optional target agent UUID in the same company.", false),
				new ToolParameter("assigneeUserId", "string", "Optional target human user UUID in the same company.", false),
				new ToolParameter("acceptanceCriteria", "string", "Acceptance checklist for the task.", false),
				new ToolParameter("taskTypeKey", "string", "Optional company Task Type key (e.g. GENERAL, CODE_CHANGE, RESEARCH, BUG, REVIEW).", false),
				new ToolParameter("customFields", "object", "Optional JSON object of structured custom field values for the task type.", false),
				new ToolParameter("idempotencyKey", "string", "Stable idempotency key to avoid duplicates on retry.", false),
				new ToolParameter("allowDuplicate", "boolean", "Allow creating a task whose open normalized title matches an existing sibling.", false)
			)
		),
		new TaskToolSpec(
			"task_update",
			"shiftwork_task_status",
			"Update a task's status, priority, description, or assignee (enforcing BLOCKED_BY_DEPENDENCIES, two-stage required fields, DONE review gates, and delegation cycle guards).",
			"PATCH",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}",
			List.of(
				new ToolParameter("taskId", "string", "UUID of the task to update.", true),
				new ToolParameter("status", "string", "BACKLOG | TODO | IN_PROGRESS | IN_REVIEW | BLOCKED | DONE | CANCELLED.", false),
				new ToolParameter("priority", "string", "LOW | MEDIUM | HIGH | URGENT.", false),
				new ToolParameter("assignedAgentId", "string", "Reassign to an active agent UUID in the company.", false),
				new ToolParameter("customFields", "object", "Optional partial JSON map of custom field updates.", false),
				new ToolParameter("expectedVersion", "integer", "Optimistic concurrency version.", false)
			)
		),
		new TaskToolSpec(
			"task_comment",
			"shiftwork_task_comment",
			"Post a progress note or reply to a task's unified TASK_THREAD blackboard (supports @mentions and idempotent clientRequestId).",
			"POST",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}/comments",
			List.of(
				new ToolParameter("taskId", "string", "UUID of the task.", true),
				new ToolParameter("body", "string", "Comment markdown body.", true),
				new ToolParameter("clientRequestId", "string", "Idempotency key for safe retries.", false)
			)
		),
		new TaskToolSpec(
			"task_ask_clarification",
			"shiftwork_task_ask_clarification",
			"Ask a structured clarification question on a task, optionally transitioning the task to BLOCKED and pausing the active run.",
			"POST",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}/clarifications",
			List.of(
				new ToolParameter("taskId", "string", "UUID of the task.", true),
				new ToolParameter("question", "string", "Concise clarification question.", true),
				new ToolParameter("addresseeType", "string", "USER | AGENT | ANY_HUMAN.", true),
				new ToolParameter("addresseeUserId", "string", "Required when addresseeType is USER.", false),
				new ToolParameter("addresseeAgentId", "string", "Required when addresseeType is AGENT.", false)
			)
		),
		new TaskToolSpec(
			"task_answer_clarification",
			"shiftwork_task_answer_clarification",
			"Answer a pending NOT_CREATOR or ANYONE clarification assigned to you on a task, unblocking it and resuming waiting runs.",
			"POST",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}/clarifications/{clarificationId}/answer",
			List.of(
				new ToolParameter("taskId", "string", "UUID of the task.", true),
				new ToolParameter("clarificationId", "string", "UUID of the pending clarification.", true),
				new ToolParameter("selectedOption", "string", "Optional selected choice label when options were provided.", false),
				new ToolParameter("answerText", "string", "Clarification answer text.", false)
			)
		),
		new TaskToolSpec(
			"task_link_relation",
			"shiftwork_task_link_relation",
			"Connect two company tasks with a typed dependency edge (BLOCKS, DISCOVERED_FROM, or RELATES_TO).",
			"POST",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}/relations",
			List.of(
				new ToolParameter("taskId", "string", "Source task UUID.", true),
				new ToolParameter("targetTaskId", "string", "Target task UUID.", true),
				new ToolParameter("relationType", "string", "BLOCKS | DISCOVERED_FROM | RELATES_TO.", true),
				new ToolParameter("direction", "string", "OUTGOING (default) or INCOMING.", false)
			)
		),
		new TaskToolSpec(
			"task_link_work_product",
			"shiftwork_publish_artifact",
			"Register a deliverable (branch, commit, pull request, preview URL, document, or artifact) on a task.",
			"POST",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}/work-products",
			List.of(
				new ToolParameter("taskId", "string", "Target task UUID.", true),
				new ToolParameter("productType", "string", "BRANCH | COMMIT | PULL_REQUEST | PREVIEW_URL | DOCUMENT | ARTIFACT | RUNTIME_SERVICE.", true),
				new ToolParameter("title", "string", "Human-readable deliverable title.", true),
				new ToolParameter("url", "string", "Optional URL or relative preview link.", false),
				new ToolParameter("branchName", "string", "Optional Git branch name.", false),
				new ToolParameter("commitSha", "string", "Optional Git commit SHA.", false),
				new ToolParameter("isPrimary", "boolean", "Mark as the primary deliverable on the task.", false)
			)
		),
		new TaskToolSpec(
			"task_submit_review",
			"shiftwork_task_submit_review",
			"Record an APPROVED or CHANGES_REQUESTED sign-off decision against the task's current contract version (respects NOT_AUTHOR & HUMAN_REQUIRED policies).",
			"POST",
			"/api/agent-tools/companies/{companyId}/tasks/{taskId}/reviews",
			List.of(
				new ToolParameter("taskId", "string", "Target task UUID.", true),
				new ToolParameter("outcome", "string", "APPROVED | CHANGES_REQUESTED.", true),
				new ToolParameter("note", "string", "Structured verification findings or feedback note.", false)
			)
		)
	);

	public static List<TaskToolSpec> all() {
		return SPECS;
	}
}
