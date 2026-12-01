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
	public static final String TASK_UPDATED = "task.updated";

	public static final String DOCUMENT_CREATED = "document.created";
	public static final String DOCUMENT_UPDATED = "document.updated";

	public static final String CHAT_THREAD_CREATED = "chat.thread_created";
	public static final String CHAT_TURNED_INTO_TASK = "chat.turned_into_task";

	public static final String RUN_CREATED = "run.created";
	public static final String RUN_QUEUED_FOR_RUNNER = "run.queued_for_runner";
	public static final String RUN_COMPLETED = "run.completed";

	public static final String SERVICE_ERROR = "service.error";
}
