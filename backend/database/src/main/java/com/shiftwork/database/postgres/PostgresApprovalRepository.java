package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.ApprovalRepository;
import com.shiftwork.domain.ApprovalModels.*;
import com.shiftwork.domain.ConnectionAuthKind;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresApprovalRepository implements ApprovalRepository {

	private static final String SELECT = """
		select ap.*, a.name as agent_name, coalesce(u.display_name, u.email) as decided_by_label
		  from shiftwork_work.approvals ap
		  join shiftwork_agent.agents a on a.id = ap.agent_id and a.company_id = ap.company_id
		  left join shiftwork_auth.users u on u.id = ap.decided_by_user_id
		""";

	private final DSLContext db;
	private final JsonMapper json;

	PostgresApprovalRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public List<ApprovalRequest> list(UUID companyId, ApprovalStatus status) {
		return db.fetch(SELECT + """
			 where ap.company_id = ?
			   and (cast(? as text) is null or ap.status = ?)
			 order by ap.requested_at desc, ap.id
			""", companyId, status == null ? null : status.name(), status == null ? null : status.name())
			.map(this::mapRow);
	}

	@Override
	public Optional<ApprovalRequest> find(UUID companyId, UUID approvalId) {
		return db.fetchOptional(SELECT + " where ap.company_id = ? and ap.id = ?", companyId, approvalId)
			.map(this::mapRow);
	}

	@Override
	public ApprovalRequest create(UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, String payloadDiffJson, String riskTier) {
		UUID id = UUID.randomUUID();
		String cleanRisk = (riskTier == null || riskTier.isBlank()) ? "MEDIUM" : riskTier.strip();
		db.execute("""
			insert into shiftwork_work.approvals(id, company_id, agent_id, run_id, task_id, action_kind, summary, payload_diff_json, risk_tier)
			values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?)
			""", id, companyId, agentId, runId, taskId, actionKind.name(), summary, payloadDiffJson, cleanRisk);
		return find(companyId, id).orElseThrow();
	}

	@Override
	@Transactional
	public Optional<DecisionOutcome> decide(UUID approvalId, UUID ownerUserId, ApprovalDecision decision, String note) {
		var rowOpt = db.fetchOptional("""
			select ap.id, ap.company_id, ap.agent_id, ap.task_id, ap.run_id, ap.action_kind, ap.status
			  from shiftwork_work.approvals ap
			  join shiftwork_company.company_memberships m on m.company_id = ap.company_id
			 where ap.id = ? and m.user_id = ? and m.role = 'OWNER'
			 for update of ap
			""", approvalId, ownerUserId);
		if (rowOpt.isEmpty()) return Optional.empty();
		Record row = rowOpt.get();
		ApprovalStatus currentStatus = row.get("status", ApprovalStatus.class);
		if (currentStatus != ApprovalStatus.PENDING) {
			throw new IllegalStateException("APPROVAL_ALREADY_DECIDED");
		}
		UUID companyId = row.get("company_id", UUID.class);
		UUID agentId = row.get("agent_id", UUID.class);
		UUID taskId = row.get("task_id", UUID.class);
		UUID runId = row.get("run_id", UUID.class);
		ApprovalActionKind actionKind = row.get("action_kind", ApprovalActionKind.class);

		db.execute("""
			update shiftwork_work.approvals
			   set status = ?, decided_by_user_id = ?, decision_note = ?, decided_at = clock_timestamp()
			 where id = ? and status = 'PENDING'
			""", decision.name(), ownerUserId, note, approvalId);

		boolean resumed = false;
		boolean cancelled = false;
		if (decision == ApprovalDecision.APPROVED && actionKind == ApprovalActionKind.ACTIVATE_AGENT) {
			db.execute("""
				update shiftwork_agent.agents set status = 'ACTIVE', updated_at = clock_timestamp()
				 where company_id = ? and id = ? and status = 'ONBOARDING'
				""", companyId, agentId);
		}
		if (runId != null) {
			if (taskId != null) {
				db.fetch("select id from shiftwork_work.tasks where company_id = ? and id = ? for update", companyId, taskId);
			}
			var runOpt = db.fetchOptional("""
				select status, auth_kind, connection_id, runner_id
				  from shiftwork_work.task_runs
				 where company_id = ? and id = ?
				 for update
				""", companyId, runId);
			if (runOpt.isPresent() && "AWAITING_APPROVAL".equals(runOpt.get().get(0, String.class))) {
				if (decision == ApprovalDecision.APPROVED) {
					ConnectionAuthKind auth = runOpt.get().get(1, ConnectionAuthKind.class);
					UUID connId = runOpt.get().get(2, UUID.class);
					UUID runnerId = runOpt.get().get(3, UUID.class);
					String nextStatus = connId == null ? "QUEUED_NO_CONNECTION"
						: (auth == ConnectionAuthKind.CLOUD_SIWC_OAUTH || auth == ConnectionAuthKind.SERVER_API_KEY
							|| (auth != null && auth.isLocalCliSubscription() && runnerId == null))
							? "QUEUED" : "AWAITING_LOCAL_RUNNER";
					resumed = db.execute("""
						update shiftwork_work.task_runs
						   set status = ?
						 where company_id = ? and id = ? and status = 'AWAITING_APPROVAL'
						""", nextStatus, companyId, runId) == 1;
				} else {
					cancelled = db.execute("""
						update shiftwork_work.task_runs
						   set status = 'CANCELLED', failure_kind = 'CANCELLED',
						       failure_message = coalesce(nullif(?, ''), 'Rejected in approvals inbox.'),
						       finished_at = clock_timestamp(), lease_expires_at = null
						 where company_id = ? and id = ? and status = 'AWAITING_APPROVAL'
						""", note, companyId, runId) == 1;
					if (cancelled && taskId != null) {
						db.execute("""
							update shiftwork_work.tasks set active_run_id = null, updated_at = clock_timestamp()
							 where company_id = ? and id = ? and active_run_id = ?
							""", companyId, taskId, runId);
					}
				}
			}
		}
		return Optional.of(new DecisionOutcome(approvalId, companyId, agentId, taskId, runId,
			actionKind, decision, resumed, cancelled));
	}

	private ApprovalRequest mapRow(Record r) {
		JSONB diff = r.get("payload_diff_json", JSONB.class);
		Object diffObj = diff == null ? null : json.readTree(diff.data());
		return new ApprovalRequest(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("agent_id", UUID.class),
			r.get("agent_name", String.class),
			r.get("task_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("action_kind", ApprovalActionKind.class),
			r.get("summary", String.class),
			diffObj,
			r.get("risk_tier", String.class),
			r.get("status", ApprovalStatus.class),
			r.get("requested_at", Instant.class),
			r.get("decided_by_label", String.class),
			r.get("decided_at", Instant.class));
	}
}
