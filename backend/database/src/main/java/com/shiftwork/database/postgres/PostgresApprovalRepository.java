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
		return createForAcp(companyId, agentId, runId, taskId, actionKind, summary, payloadDiffJson, riskTier, null);
	}

	@Override
	public ApprovalRequest createForAcp(UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, String payloadDiffJson, String riskTier,
		String acpPermissionRequestId) {
		UUID id = UUID.randomUUID();
		String cleanRisk = (riskTier == null || riskTier.isBlank()) ? "MEDIUM" : riskTier.strip();
		Integer taskContractVersion = taskId == null ? null : db.fetchOptional(
			"select contract_version from shiftwork_work.tasks where company_id = ? and id = ?", companyId, taskId)
			.map(r -> r.get(0, Integer.class)).orElse(null);
		db.execute("""
			insert into shiftwork_work.approvals(id, company_id, agent_id, run_id, task_id, action_kind, summary, payload_diff_json, risk_tier, task_contract_version, acp_permission_request_id)
			values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?)
			""", id, companyId, agentId, runId, taskId, actionKind.name(), summary, payloadDiffJson, cleanRisk,
			taskContractVersion, acpPermissionRequestId);
		return find(companyId, id).orElseThrow();
	}

	@Override
	@Transactional
	public Optional<DecisionOutcome> decide(UUID approvalId, UUID ownerUserId, ApprovalDecision decision, String note) {
		return decide(approvalId, ownerUserId, decision, note, null);
	}

	@Override
	@Transactional
	public Optional<DecisionOutcome> decide(UUID approvalId, UUID ownerUserId, ApprovalDecision decision, String note,
		String selectedOptionId) {
		var rowOpt = db.fetchOptional("""
			select ap.id, ap.company_id, ap.agent_id, ap.task_id, ap.run_id, ap.action_kind, ap.status, ap.approved_task_id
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
		UUID approvedTaskId = row.get("approved_task_id", UUID.class);

		String cleanOption = (selectedOptionId == null || selectedOptionId.isBlank())
			? (decision == ApprovalDecision.APPROVED ? "allow_once" : "reject_once")
			: selectedOptionId.strip();
		db.execute("""
			update shiftwork_work.approvals
			   set status = ?, decided_by_user_id = ?, decision_note = ?,
			       acp_selected_option_id = ?, decided_at = clock_timestamp()
			 where id = ? and status = 'PENDING'
			""", decision.name(), ownerUserId, note, cleanOption, approvalId);

		boolean resumed = false;
		boolean cancelled = false;
		if (decision == ApprovalDecision.APPROVED && actionKind == ApprovalActionKind.ACTIVATE_AGENT) {
			db.execute("""
				update shiftwork_agent.agents set status = 'ACTIVE', updated_at = clock_timestamp()
				 where company_id = ? and id = ? and status = 'ONBOARDING'
				""", companyId, agentId);
		}
		if (runId != null && actionKind != ApprovalActionKind.CREATE_TASK && actionKind != ApprovalActionKind.CREATE_SUBTASKS) {
			if (taskId != null) {
				db.fetch("select id from shiftwork_work.tasks where company_id = ? and id = ? for update", companyId, taskId);
			}
			var runOpt = db.fetchOptional("""
				select status, auth_kind, connection_id, runner_id, acp_approval_in_place
				  from shiftwork_work.task_runs
				 where company_id = ? and id = ?
				 for update
				""", companyId, runId);
			if (runOpt.isPresent() && "AWAITING_APPROVAL".equals(runOpt.get().get(0, String.class))) {
				if (decision == ApprovalDecision.APPROVED) {
					ConnectionAuthKind auth = runOpt.get().get(1, ConnectionAuthKind.class);
					UUID connId = runOpt.get().get(2, UUID.class);
					UUID runnerId = runOpt.get().get(3, UUID.class);
					boolean inPlace = Boolean.TRUE.equals(runOpt.get().get(4, Boolean.class));
					String nextStatus = inPlace ? "RUNNING"
						: connId == null ? "QUEUED_NO_CONNECTION"
						: (auth == ConnectionAuthKind.CLOUD_SIWC_OAUTH || auth == ConnectionAuthKind.SERVER_API_KEY
							|| (auth != null && auth.isLocalCliSubscription() && runnerId == null))
							? "QUEUED" : "AWAITING_LOCAL_RUNNER";
					resumed = db.execute("""
						update shiftwork_work.task_runs
						   set status = ?,
						       runtime_phase = 'RESUMING',
						       pending_approval_id = null,
						       lease_expires_at = case when ? then clock_timestamp() + interval '120 seconds' else lease_expires_at end
						 where company_id = ? and id = ? and status = 'AWAITING_APPROVAL'
						""", nextStatus, inPlace, companyId, runId) == 1;
				} else {
					cancelled = db.execute("""
						update shiftwork_work.task_runs
						   set status = 'CANCELLED', failure_kind = 'CANCELLED',
						       failure_message = coalesce(nullif(?, ''), 'Rejected in approvals inbox.'),
						       runtime_phase = 'COMPLETED',
						       workspace_state = case
						           when workspace_state is null and run_branch is null then null
						           when workspace_state = 'FAILED' then 'FAILED'
						           else 'PRUNED'
						       end,
						       workspace_cleaned_at = case
						           when workspace_state is not null or run_branch is not null then clock_timestamp()
						           else workspace_cleaned_at
						       end,
						       pending_approval_id = null,
						       acp_approval_in_place = false,
						       finished_at = clock_timestamp(), lease_expires_at = null
						 where company_id = ? and id = ? and status = 'AWAITING_APPROVAL'
						""", note, companyId, runId) == 1;
					if (cancelled && taskId != null) {
						db.execute("""
							update shiftwork_work.tasks set active_run_id = null, updated_at = clock_timestamp()
							 where company_id = ? and id = ? and active_run_id = ?
							""", companyId, taskId, runId);
						TaskActivitySql.recordRunLifecycle(db, json, companyId, taskId, agentId, runId,
							com.shiftwork.domain.TaskActivityActorType.USER, ownerUserId, "run.cancelled", List.of(),
							"Cancelled run #" + runId.toString().substring(0, 8) + " after approval rejection",
							java.util.Map.of("runId", runId.toString(), "status", "CANCELLED"));
					}
				}
			}
		}
		return Optional.of(new DecisionOutcome(approvalId, companyId, agentId, taskId, runId,
			actionKind, decision, resumed, cancelled, approvedTaskId));
	}

	@Override
	public int countPendingOrApprovedTaskProposalsSince(UUID companyId, UUID agentId, Instant since) {
		return countUnmaterializedTaskProposalsSince(companyId, agentId, since);
	}

	@Override
	public int countUnmaterializedTaskProposalsSince(UUID companyId, UUID agentId, Instant since) {
		// Approved proposals with approved_task_id != null are already counted via shiftwork_work.tasks.
		return db.fetchSingle("""
			select count(*)
			  from shiftwork_work.approvals
			 where company_id = ? and agent_id = ?
			   and action_kind in ('CREATE_TASK', 'CREATE_SUBTASKS')
			   and (status = 'PENDING' or (status = 'APPROVED' and approved_task_id is null))
			   and requested_at >= cast(? as timestamptz)
			""", companyId, agentId, since).get(0, int.class);
	}

	@Override
	public int countRunTaskProposals(UUID companyId, UUID agentId, UUID runId) {
		if (runId == null) return 0;
		return db.fetchSingle("""
			select count(*)
			  from shiftwork_work.approvals
			 where company_id = ? and agent_id = ? and run_id = ?
			   and action_kind in ('CREATE_TASK', 'CREATE_SUBTASKS')
			   and status = 'PENDING'
			""", companyId, agentId, runId).get(0, int.class);
	}

	@Override
	public Optional<ApprovalRequest> findPendingOpenTitleTaskProposal(UUID companyId, UUID parentTaskId, String normalizedTitle) {
		return db.fetchOptional(SELECT + """
			 where ap.company_id = ?
			   and ap.action_kind in ('CREATE_TASK', 'CREATE_SUBTASKS')
			   and ap.status = 'PENDING'
			   and coalesce(nullif(ap.payload_diff_json->>'parentTaskId', '')::uuid, '00000000-0000-0000-0000-000000000000'::uuid)
			       = coalesce(cast(? as uuid), '00000000-0000-0000-0000-000000000000'::uuid)
			   and lower(btrim(coalesce(ap.payload_diff_json->>'title', ''))) = ?
			 order by ap.requested_at desc
			 limit 1
			""", companyId, parentTaskId, normalizedTitle).map(this::mapRow);
	}

	@Override
	public void attachApprovedTask(UUID companyId, UUID approvalId, UUID createdTaskId) {
		db.execute("""
			update shiftwork_work.approvals
			   set approved_task_id = ?, task_id = coalesce(task_id, ?)
			 where company_id = ? and id = ?
			""", createdTaskId, createdTaskId, companyId, approvalId);
		db.execute("""
			update shiftwork_work.task_create_idempotency_keys
			   set task_id = ?
			 where company_id = ? and approval_id = ?
			""", createdTaskId, companyId, approvalId);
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
			r.get("decided_at", Instant.class),
			r.get("approved_task_id", UUID.class),
			r.get("acp_selected_option_id", String.class));
	}
}
