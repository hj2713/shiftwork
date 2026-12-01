package com.shiftwork.database.postgres;

import com.shiftwork.domain.TaskActivityActorType;
import com.shiftwork.domain.TaskActivityCategory;
import com.shiftwork.domain.TaskModels.TaskActivityChange;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jooq.DSLContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Package-private transactional helper for writing structured task activity diffs inside :database.
 */
final class TaskActivitySql {

	private TaskActivitySql() {}

	static void record(DSLContext db, JsonMapper json, UUID companyId, UUID taskId,
		TaskActivityActorType actorType, UUID actorUserId, UUID actorAgentId, String actorLabel,
		UUID runId, String actionCode, TaskActivityCategory category,
		List<TaskActivityChange> changes, String summary, Map<String, Object> metadata) {
		if (companyId == null || taskId == null) return;
		var seqRow = db.fetchOptional("""
			update shiftwork_work.tasks
			   set next_activity_seq = next_activity_seq + 1
			 where company_id = ? and id = ?
			 returning next_activity_seq - 1
			""", companyId, taskId);
		if (seqRow.isEmpty()) return;
		long seq = seqRow.get().get(0, long.class);
		String changesJson = json.writeValueAsString(changes == null ? List.of() : changes);
		String metaJson = json.writeValueAsString(metadata == null ? Map.of() : metadata);
		String safeLabel = (actorLabel == null || actorLabel.isBlank()) ? "System" : actorLabel;
		if (safeLabel.length() > 160) safeLabel = safeLabel.substring(0, 160);
		String safeSummary = summary == null ? actionCode : summary;
		if (safeSummary.length() > 500) safeSummary = safeSummary.substring(0, 500);
		db.execute("""
			insert into shiftwork_work.task_activity(
			  id, company_id, task_id, seq, actor_type, actor_user_id, actor_agent_id, actor_label,
			  run_id, action_code, category, changes_json, summary, metadata_json, created_at)
			values (gen_random_uuid(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, cast(? as jsonb), clock_timestamp())
			""", companyId, taskId, seq, actorType.name(), actorUserId, actorAgentId, safeLabel,
			runId, actionCode, category.name(), changesJson, safeSummary, metaJson);
	}

	static void recordRunLifecycle(DSLContext db, JsonMapper json, UUID companyId, UUID taskId,
		UUID agentId, UUID runId, TaskActivityActorType actorType, UUID actorUserId,
		String actionCode, List<TaskActivityChange> changes, String summary, Map<String, Object> metadata) {
		if (companyId == null || taskId == null) return;
		String label = switch (actorType) {
			case USER -> actorUserId == null ? "Owner" : db.fetchOptional(
				"select coalesce(nullif(btrim(display_name), ''), email) from shiftwork_auth.users where id = ?",
				actorUserId).map(r -> r.get(0, String.class)).orElse("Owner");
			case AGENT -> agentId == null ? "Agent" : db.fetchOptional(
				"select name from shiftwork_agent.agents where company_id = ? and id = ?",
				companyId, agentId).map(r -> r.get(0, String.class)).orElse("Agent");
			case RUNNER -> "Local Runner";
			case SYSTEM -> "System";
		};
		record(db, json, companyId, taskId, actorType, actorUserId, actorType == TaskActivityActorType.AGENT ? agentId : null,
			label, runId, actionCode, TaskActivityCategory.RUNS, changes, summary, metadata);
	}
}
