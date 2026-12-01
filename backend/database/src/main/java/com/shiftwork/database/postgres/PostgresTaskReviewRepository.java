package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.TaskReviewRepository;
import com.shiftwork.domain.TaskParticipantType;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskReviewOutcome;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresTaskReviewRepository implements TaskReviewRepository {

	private final DSLContext db;

	PostgresTaskReviewRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public List<TaskReviewDecision> listByTask(UUID companyId, UUID taskId, int currentContractVersion) {
		return db.fetch("""
			select id, company_id, task_id, run_id, work_product_id, contract_version,
			       reviewer_type, reviewer_user_id, reviewer_agent_id, reviewer_label,
			       outcome, note, created_at
			  from shiftwork_work.task_review_decisions
			 where company_id = ? and task_id = ?
			 order by created_at desc, id desc
			""", companyId, taskId).map(r -> mapRow(r, currentContractVersion));
	}

	@Override
	@Transactional
	public TaskReviewDecision recordDecision(UUID companyId, UUID taskId, UUID runId, UUID workProductId,
		int contractVersion, TaskParticipantType reviewerType, UUID reviewerUserId, UUID reviewerAgentId,
		String reviewerLabel, TaskReviewOutcome outcome, String note) {
		UUID id = db.fetchSingle("""
			insert into shiftwork_work.task_review_decisions (
			  company_id, task_id, run_id, work_product_id, contract_version,
			  reviewer_type, reviewer_user_id, reviewer_agent_id, reviewer_label,
			  outcome, note, created_at)
			values (?, ?, cast(? as uuid), cast(? as uuid), ?,
			        ?, cast(? as uuid), cast(? as uuid), ?,
			        ?, ?, clock_timestamp())
			returning id
			""",
			companyId, taskId, runId, workProductId, contractVersion,
			reviewerType.name(), reviewerUserId, reviewerAgentId, reviewerLabel,
			outcome.name(), note).get(0, UUID.class);

		return db.fetchSingle("""
			select id, company_id, task_id, run_id, work_product_id, contract_version,
			       reviewer_type, reviewer_user_id, reviewer_agent_id, reviewer_label,
			       outcome, note, created_at
			  from shiftwork_work.task_review_decisions
			 where company_id = ? and id = ?
			""", companyId, id).map(r -> mapRow(r, contractVersion));
	}

	private static TaskReviewDecision mapRow(Record r, int currentContractVersion) {
		int ver = r.get("contract_version", int.class);
		return new TaskReviewDecision(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("work_product_id", UUID.class),
			ver,
			r.get("reviewer_type", TaskParticipantType.class),
			r.get("reviewer_user_id", UUID.class),
			r.get("reviewer_agent_id", UUID.class),
			r.get("reviewer_label", String.class),
			r.get("outcome", TaskReviewOutcome.class),
			r.get("note", String.class),
			ver < currentContractVersion,
			r.get("created_at", Instant.class)
		);
	}
}
