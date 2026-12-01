package com.shiftwork.audit.core;

/**
 * Canonical audit action codes grouped by domain so all services emit consistent event names.
 */
public final class AuditAction {

	private AuditAction() {}

	public static final String AGENT_CREATED = "agent.created";
	public static final String AGENT_UPDATED = "agent.updated";
	public static final String AGENT_PAUSED = "agent.paused";
	public static final String AGENT_RESUMED = "agent.resumed";
	public static final String COMPANY_EMERGENCY_PAUSED = "company.emergency_paused";
	public static final String COMPANY_EMERGENCY_RESUMED = "company.emergency_resumed";

	public static final String TASK_CREATED = "task.created";
	public static final String TASK_PROPOSED_BY_AGENT = "task.proposed_by_agent";
	public static final String TASK_UPDATED = "task.updated";
	public static final String TASK_RELATION_ADDED = "task.relation_added";
	public static final String TASK_RELATION_REMOVED = "task.relation_removed";
	public static final String TASK_DEPENDENCIES_RESOLVED = "task.dependencies_resolved";
	public static final String TASK_SUBTASKS_COMPLETED = "task.subtasks_completed";
	public static final String TASK_TYPE_CREATED = "task.type_created";
	public static final String TASK_TYPE_UPDATED = "task.type_updated";
	public static final String TASK_WORK_PRODUCT_LINKED = "task.work_product_linked";
	public static final String TASK_WORK_PRODUCT_UPDATED = "task.work_product_updated";
	public static final String TASK_WORK_PRODUCT_MERGED = "task.work_product_merged";
	public static final String TASK_REVIEW_APPROVED = "task.review_approved";
	public static final String TASK_CHANGES_REQUESTED = "task.changes_requested";
	public static final String TASK_PARTICIPANT_ADDED = "task.participant_added";
	public static final String TASK_PARTICIPANT_REMOVED = "task.participant_removed";
	public static final String TASK_LABEL_CREATED = "task.label_created";
	public static final String TASK_LABEL_UPDATED = "task.label_updated";
	public static final String TASK_LABEL_DELETED = "task.label_deleted";
	public static final String TASK_LABEL_ATTACHED = "task.label_attached";
	public static final String TASK_LABEL_DETACHED = "task.label_detached";
	public static final String TASK_COMMENT_POSTED = "task.comment_posted";
	public static final String TASK_CLARIFICATION_REQUESTED = "task.clarification_requested";
	public static final String TASK_CLARIFICATION_ANSWERED = "task.clarification_answered";
	public static final String TASK_CLARIFICATION_DISMISSED = "task.clarification_dismissed";
	public static final String TASK_CLARIFICATION_ESCALATED = "task.clarification_escalated";
	public static final String TASK_WAKEUP_TRIGGERED = "task.wakeup_triggered";

	public static final String DOCUMENT_CREATED = "document.created";
	public static final String DOCUMENT_UPDATED = "document.updated";

	public static final String CHAT_THREAD_CREATED = "chat.thread_created";
	public static final String CHAT_TURNED_INTO_TASK = "chat.turned_into_task";

	public static final String RUN_CREATED = "run.created";
	public static final String RUN_QUEUED_FOR_RUNNER = "run.queued_for_runner";
	public static final String RUN_COMPLETED = "run.completed";

	public static final String SERVICE_ERROR = "service.error";
}
