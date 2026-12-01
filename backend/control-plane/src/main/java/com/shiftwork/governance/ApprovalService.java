package com.shiftwork.governance;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ApprovalRepository;
import com.shiftwork.database.repository.ApprovalRepository.DecisionOutcome;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ApprovalModels.*;
import com.shiftwork.run.RunLifecycleListener;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.task.TaskService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ApprovalService {

	private final ApprovalRepository repo;
	private final CompanyService companies;
	private final AgentService agents;
	private final AuditService audit;
	private final JsonMapper json;
	private final ObjectProvider<List<RunLifecycleListener>> listeners;
	private final ObjectProvider<TaskService> taskServiceProvider;
	private final ObjectProvider<com.shiftwork.doc.DocumentService> documentServiceProvider;
	private final OutputRedactor redactor;

	@Autowired
	ApprovalService(ApprovalRepository repo, CompanyService companies, AgentService agents,
		AuditService audit, JsonMapper json, ObjectProvider<List<RunLifecycleListener>> listeners,
		ObjectProvider<TaskService> taskServiceProvider,
		ObjectProvider<com.shiftwork.doc.DocumentService> documentServiceProvider,
		ObjectProvider<OutputRedactor> redactorProvider) {
		this.repo = repo;
		this.companies = companies;
		this.agents = agents;
		this.audit = audit;
		this.json = json;
		this.listeners = listeners;
		this.taskServiceProvider = taskServiceProvider;
		this.documentServiceProvider = documentServiceProvider;
		this.redactor = redactorProvider == null ? new OutputRedactor() : redactorProvider.getIfAvailable(OutputRedactor::new);
	}

	ApprovalService(ApprovalRepository repo, CompanyService companies, AgentService agents,
		AuditService audit, JsonMapper json, ObjectProvider<List<RunLifecycleListener>> listeners,
		ObjectProvider<TaskService> taskServiceProvider,
		ObjectProvider<com.shiftwork.doc.DocumentService> documentServiceProvider) {
		this(repo, companies, agents, audit, json, listeners, taskServiceProvider, documentServiceProvider, null);
	}

	ApprovalService(ApprovalRepository repo, CompanyService companies, AgentService agents,
		AuditService audit, JsonMapper json, ObjectProvider<List<RunLifecycleListener>> listeners,
		ObjectProvider<TaskService> taskServiceProvider) {
		this(repo, companies, agents, audit, json, listeners, taskServiceProvider, null, null);
	}

	ApprovalService(ApprovalRepository repo, CompanyService companies, AgentService agents,
		AuditService audit, JsonMapper json, ObjectProvider<List<RunLifecycleListener>> listeners) {
		this(repo, companies, agents, audit, json, listeners, null, null, null);
	}

	public ApprovalRequest get(AuthenticatedUser user, UUID companyId, UUID approvalId) {
		companies.requireOwner(user, companyId);
		return repo.find(companyId, approvalId).orElseThrow(ApiException::notFound);
	}

	public List<ApprovalRequest> list(AuthenticatedUser user, UUID companyId, ApprovalStatus status) {
		return list(user, companyId, status, null);
	}

	public List<ApprovalRequest> list(AuthenticatedUser user, UUID companyId, ApprovalStatus status, UUID agentId) {
		companies.requireOwner(user, companyId);
		List<ApprovalRequest> rows = repo.list(companyId, status == null ? ApprovalStatus.PENDING : status);
		if (agentId == null) return rows;
		return rows.stream().filter(r -> agentId.equals(r.agentId())).toList();
	}

	public Optional<ApprovalRequest> findForCompany(UUID companyId, UUID approvalId) {
		return repo.find(companyId, approvalId);
	}

	@Transactional
	public ApprovalRequest create(AuthenticatedUser user, UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, Object payloadDiff, String riskTier) {
		UUID ownerId = companies.requireOwner(user, companyId);
		agents.get(user, companyId, agentId);
		String diffJson = payloadDiff == null ? null : json.writeValueAsString(payloadDiff);
		ApprovalRequest created = repo.create(companyId, agentId, runId, taskId, actionKind, summary.strip(), diffJson, riskTier);
		audit.record(companyId, agentId, runId, ownerId, "approval.requested", "COMPANY", created.id(),
			"Approval requested: " + created.actionKind());
		return created;
	}

	@Transactional
	public ApprovalRequest createAgentTaskProposal(UUID companyId, UUID agentId, UUID runId, UUID parentTaskId,
		ApprovalActionKind actionKind, String summary, Object payloadDiff, String riskTier) {
		String diffJson = payloadDiff == null ? null : json.writeValueAsString(payloadDiff);
		ApprovalRequest created = repo.create(companyId, agentId, runId, parentTaskId, actionKind,
			summary.strip(), diffJson, riskTier);
		audit.record(companyId, agentId, runId, null, "approval.requested", "COMPANY", created.id(),
			"Agent task proposal requested: " + created.actionKind());
		return created;
	}

	public int countPendingOrApprovedTaskProposalsSince(UUID companyId, UUID agentId, Instant since) {
		return repo.countPendingOrApprovedTaskProposalsSince(companyId, agentId, since);
	}

	public int countUnmaterializedTaskProposalsSince(UUID companyId, UUID agentId, Instant since) {
		return repo.countUnmaterializedTaskProposalsSince(companyId, agentId, since);
	}

	public int countRunTaskProposals(UUID companyId, UUID agentId, UUID runId) {
		return repo.countRunTaskProposals(companyId, agentId, runId);
	}

	public Optional<ApprovalRequest> findPendingOpenTitleTaskProposal(UUID companyId, UUID parentTaskId, String normalizedTitle) {
		return repo.findPendingOpenTitleTaskProposal(companyId, parentTaskId, normalizedTitle);
	}

	@Transactional
	public ApprovalRequest createAcpPermissionApproval(UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, Object payloadDiff, String riskTier,
		String acpPermissionRequestId) {
		String safeSummary = redactor.redact(summary.strip());
		String diffJson = payloadDiff == null ? null : json.writeValueAsString(redactPayloadNode(json.valueToTree(payloadDiff)));
		ApprovalRequest created = repo.createForAcp(companyId, agentId, runId, taskId,
			actionKind == null ? ApprovalActionKind.TOOL_PERMISSION : actionKind,
			safeSummary, diffJson, riskTier, acpPermissionRequestId);
		audit.record(companyId, agentId, runId, null, "approval.requested", "COMPANY", created.id(),
			"ACP approval requested: " + created.actionKind());
		return created;
	}

	private JsonNode redactPayloadNode(JsonNode node) {
		if (node == null || node.isNull()) return node;
		if (node.isString()) {
			return json.valueToTree(redactor.redact(node.asString()).replace("\u0000", ""));
		}
		if (node.isObject()) {
			var obj = json.createObjectNode();
			for (var entry : node.properties()) {
				obj.set(entry.getKey(), redactPayloadNode(entry.getValue()));
			}
			return obj;
		}
		if (node.isArray()) {
			var arr = json.createArrayNode();
			for (var item : node) arr.add(redactPayloadNode(item));
			return arr;
		}
		return node;
	}

	public Optional<ApprovalRequest> findForRun(UUID companyId, UUID runId, UUID approvalId) {
		return repo.findForRun(companyId, runId, approvalId);
	}

	@Transactional
	public DecisionOutcome decide(AuthenticatedUser user, UUID companyId, UUID approvalId,
		ApprovalDecision decision, String note) {
		return decide(user, companyId, approvalId, decision, note, null);
	}

	@Transactional
	public DecisionOutcome decide(AuthenticatedUser user, UUID companyId, UUID approvalId,
		ApprovalDecision decision, String note, String selectedOptionId) {
		UUID ownerId = companies.requireOwnerOrCurrentUserId(user, companyId);
		if (companyId != null && selectedOptionId != null && !selectedOptionId.isBlank()) {
			repo.find(companyId, approvalId).ifPresent(existing -> validateSelectedOption(existing, decision, selectedOptionId));
		}
		try {
			var outcome = ((selectedOptionId == null || selectedOptionId.isBlank())
				? repo.decide(approvalId, ownerId, decision, note)
				: repo.decide(approvalId, ownerId, decision, note, selectedOptionId))
				.orElseThrow(ApiException::notFound);
			if (companyId != null && !companyId.equals(outcome.companyId())) {
				throw ApiException.notFound();
			}
			UUID approvedTaskId = outcome.approvedTaskId();
			if (decision == ApprovalDecision.APPROVED
				&& (outcome.actionKind() == ApprovalActionKind.CREATE_TASK
					|| outcome.actionKind() == ApprovalActionKind.CREATE_SUBTASKS)) {
				TaskService taskService = taskServiceProvider == null ? null : taskServiceProvider.getIfAvailable();
				if (taskService != null) {
					ApprovalRequest req = repo.find(outcome.companyId(), approvalId).orElseThrow();
					TaskRepository.Changes changes = parseProposedTaskChanges(req);
					TaskRepository.Detail created = taskService.createApprovedAgentTask(
						outcome.companyId(), outcome.agentId(), outcome.runId(), ownerId, approvalId, changes);
					approvedTaskId = created.summary().id();
					repo.attachApprovedTask(outcome.companyId(), approvalId, approvedTaskId);
				}
			}
			if (decision == ApprovalDecision.APPROVED && outcome.actionKind() == ApprovalActionKind.PUBLISH_DOC) {
				var docService = documentServiceProvider == null ? null : documentServiceProvider.getIfAvailable();
				if (docService != null) {
					ApprovalRequest req = repo.find(outcome.companyId(), approvalId).orElseThrow();
					JsonNode node = req.payloadDiffJson() instanceof JsonNode jn
						? jn : json.valueToTree(req.payloadDiffJson());
					String docTitle = text(node, "title");
					String docContent = text(node, "content");
					if (docContent == null) docContent = text(node, "contentPreview");
					if (docTitle != null && !docTitle.isBlank() && docContent != null) {
						docService.createForAgentRun(outcome.companyId(), ownerId, outcome.agentId(),
							outcome.runId(), docTitle, docContent);
					}
				}
			}
			audit.record(outcome.companyId(), outcome.agentId(), outcome.runId(), ownerId,
				decision == ApprovalDecision.APPROVED ? "approval.approved" : "approval.rejected",
				"COMPANY", approvalId, "Approval " + decision.name().toLowerCase());
			if (outcome.runCancelled() && outcome.runId() != null) {
				notifyRunCancelled(outcome.companyId(), outcome.runId());
			}
			return new DecisionOutcome(outcome.approvalId(), outcome.companyId(), outcome.agentId(), outcome.taskId(),
				outcome.runId(), outcome.actionKind(), outcome.decision(), outcome.runResumed(), outcome.runCancelled(),
				approvedTaskId);
		} catch (IllegalStateException ex) {
			if ("APPROVAL_ALREADY_DECIDED".equals(ex.getMessage())) {
				throw ApiException.conflict("APPROVAL_ALREADY_DECIDED", "This approval request has already been decided.");
			}
			throw ex;
		}
	}

	private TaskRepository.Changes parseProposedTaskChanges(ApprovalRequest req) {
		JsonNode node = req.payloadDiffJson() instanceof JsonNode jn
			? jn : json.valueToTree(req.payloadDiffJson());
		String title = text(node, "title");
		String description = text(node, "description");
		TaskStatus status = parseEnum(text(node, "status"), TaskStatus.class, TaskStatus.TODO);
		TaskPriority priority = parseEnum(text(node, "priority"), TaskPriority.class, TaskPriority.MEDIUM);
		UUID assignedAgentId = parseUuid(node, "assignedAgentId");
		UUID assigneeUserId = parseUuid(node, "assigneeUserId");
		TaskAssigneeType assigneeType = parseEnum(text(node, "assigneeType"), TaskAssigneeType.class,
			assignedAgentId != null ? TaskAssigneeType.AGENT
				: assigneeUserId != null ? TaskAssigneeType.USER : TaskAssigneeType.NONE);
		UUID parentTaskId = parseUuid(node, "parentTaskId");
		if (parentTaskId == null && req.actionKind() == ApprovalActionKind.CREATE_SUBTASKS) {
			parentTaskId = req.taskId();
		}
		String acceptanceCriteria = text(node, "acceptanceCriteria");
		Instant dueAt = parseInstant(node, "dueAt");
		List<UUID> linkedDocIds = parseUuidList(node, "linkedDocIds");
		List<UUID> labelIds = parseUuidList(node, "labelIds");
		UUID taskTypeId = parseUuid(node, "taskTypeId");
		String taskTypeKey = text(node, "taskTypeKey");
		if (taskTypeKey == null) taskTypeKey = text(node, "taskType");
		TaskReviewPolicy reviewPolicy = parseEnum(text(node, "reviewPolicy"), TaskReviewPolicy.class, null);
		Map<String, Object> customFields = null;
		JsonNode customNode = node.get("customFields");
		if (customNode != null && customNode.isObject()) {
			customFields = new java.util.LinkedHashMap<>();
			for (var prop : customNode.properties()) {
				JsonNode v = prop.getValue();
				customFields.put(prop.getKey(), v == null || v.isNull() ? null : json.convertValue(v, Object.class));
			}
		}
		return new TaskRepository.Changes(
			title == null ? req.summary() : title.strip(),
			description,
			status,
			priority,
			assigneeType,
			assigneeUserId,
			assignedAgentId,
			null,
			dueAt,
			linkedDocIds,
			acceptanceCriteria,
			labelIds,
			null,
			null, null, null, null, null,
			parentTaskId,
			taskTypeId,
			taskTypeKey,
			customFields,
			reviewPolicy,
			Set.of());
	}

	private static String text(JsonNode node, String key) {
		if (node == null || !node.hasNonNull(key)) return null;
		return node.get(key).asString();
	}

	private static Instant parseInstant(JsonNode node, String key) {
		String raw = text(node, key);
		if (raw == null || raw.isBlank()) return null;
		try {
			return Instant.parse(raw.strip());
		} catch (java.time.DateTimeException ex) {
			throw ApiException.invalid("INVALID_INPUT", "Invalid ISO timestamp for " + key);
		}
	}

	private static UUID parseUuid(JsonNode node, String key) {
		String raw = text(node, key);
		if (raw == null || raw.isBlank()) return null;
		try {
			return UUID.fromString(raw.strip());
		} catch (IllegalArgumentException ex) {
			throw ApiException.invalid("INVALID_INPUT", "Invalid UUID for " + key);
		}
	}

	private static List<UUID> parseUuidList(JsonNode node, String key) {
		if (node == null || !node.hasNonNull(key) || !node.get(key).isArray()) return List.of();
		List<UUID> out = new ArrayList<>();
		for (JsonNode item : node.get(key)) {
			if (item.isString() && !item.asString().isBlank()) {
				try {
					out.add(UUID.fromString(item.asString().strip()));
				} catch (IllegalArgumentException ex) {
					throw ApiException.invalid("INVALID_INPUT", "Invalid UUID in " + key);
				}
			}
		}
		return out;
	}

	private static <E extends Enum<E>> E parseEnum(String raw, Class<E> enumType, E fallback) {
		if (raw == null || raw.isBlank()) return fallback;
		try {
			return Enum.valueOf(enumType, raw.strip());
		} catch (IllegalArgumentException ex) {
			return fallback;
		}
	}

	private void notifyRunCancelled(UUID companyId, UUID runId) {
		if (listeners == null) return;
		var list = listeners.getIfAvailable();
		if (list == null || list.isEmpty()) return;
		Runnable notify = () -> {
			for (var l : list) {
				l.onRunCompleted(companyId, runId, RunStatus.CANCELLED, null, "Rejected in approvals inbox.", null, null);
			}
		};
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override public void afterCommit() { notify.run(); }
			});
		} else {
			notify.run();
		}
	}

	private void validateSelectedOption(ApprovalRequest existing, ApprovalDecision decision, String selectedOptionId) {
		if (existing.payloadDiffJson() == null) return;
		JsonNode node = existing.payloadDiffJson() instanceof JsonNode jn
			? jn : json.valueToTree(existing.payloadDiffJson());
		JsonNode options = node.get("options");
		if (options == null || !options.isArray() || options.isEmpty()) return;
		String matchedKind = null;
		for (var opt : options) {
			if (selectedOptionId.equals(opt.path("optionId").asString(null))) {
				matchedKind = opt.path("kind").asString("");
				break;
			}
		}
		if (matchedKind == null) {
			throw ApiException.invalid("INVALID_OPTION_ID", "Selected optionId does not belong to this approval request.");
		}
		if (decision == ApprovalDecision.APPROVED && matchedKind.startsWith("reject")) {
			throw ApiException.invalid("OPTION_DECISION_MISMATCH", "Cannot use a reject option when approving.");
		}
		if (decision == ApprovalDecision.REJECTED && matchedKind.startsWith("allow")) {
			throw ApiException.invalid("OPTION_DECISION_MISMATCH", "Cannot use an allow option when rejecting.");
		}
	}
}
