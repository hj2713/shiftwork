package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.Phase4HarnessRepository;
import com.shiftwork.domain.Phase4HarnessModels.*;
import java.time.Instant;
import java.util.*;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresPhase4HarnessRepository implements Phase4HarnessRepository {

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
	private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

	private final DSLContext db;
	private final JsonMapper json;

	PostgresPhase4HarnessRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public EntityLink upsertEntityLink(
		UUID companyId,
		EntityLinkType sourceType,
		String sourceId,
		EntityLinkType targetType,
		String targetId,
		String relation,
		Map<String, Object> metadata,
		EntityActorType createdByType,
		UUID createdById
	) {
		UUID id = UUID.randomUUID();
		String metadataJson = json.writeValueAsString(metadata == null ? Map.of() : metadata);
		Record row = db.fetchOne("""
			insert into shiftwork_work.entity_links (
			  id, company_id, source_type, source_id, target_type, target_id,
			  relation, metadata_json, created_by_type, created_by_id
			) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?)
			on conflict (company_id, source_type, source_id, target_type, target_id, relation)
			do update set metadata_json = excluded.metadata_json
			returning *
			""", id, companyId, sourceType.name(), sourceId, targetType.name(), targetId,
			relation, metadataJson,
			(createdByType == null ? EntityActorType.SYSTEM : createdByType).name(), createdById);
		return toEntityLink(row);
	}

	@Override
	public List<EntityLink> findLinksFrom(UUID companyId, EntityLinkType sourceType, String sourceId) {
		return db.fetch("""
			select * from shiftwork_work.entity_links
			where company_id = ? and source_type = ? and source_id = ?
			order by created_at asc
			""", companyId, sourceType.name(), sourceId).map(this::toEntityLink);
	}

	@Override
	public List<EntityLink> findLinksTo(UUID companyId, EntityLinkType targetType, String targetId) {
		return db.fetch("""
			select * from shiftwork_work.entity_links
			where company_id = ? and target_type = ? and target_id = ?
			order by created_at asc
			""", companyId, targetType.name(), targetId).map(this::toEntityLink);
	}

	@Override
	public List<EntityLink> traverseGraph(UUID companyId, EntityLinkType rootType, String rootId, int maxDepth) {
		int boundedDepth = Math.max(1, Math.min(maxDepth, 5));
		Set<String> visitedNodes = new HashSet<>();
		Set<UUID> seenLinkIds = new LinkedHashSet<>();
		List<EntityLink> collected = new ArrayList<>();
		record NodeKey(EntityLinkType type, String id) {}
		ArrayDeque<NodeKey> frontier = new ArrayDeque<>();
		frontier.add(new NodeKey(rootType, rootId));
		visitedNodes.add(rootType.name() + ":" + rootId);

		for (int depth = 0; depth < boundedDepth && !frontier.isEmpty(); depth++) {
			int levelSize = frontier.size();
			for (int i = 0; i < levelSize; i++) {
				NodeKey current = frontier.poll();
				if (current == null) continue;
				for (EntityLink link : findLinksFrom(companyId, current.type(), current.id())) {
					if (seenLinkIds.add(link.id())) {
						collected.add(link);
					}
					String nextKey = link.targetType().name() + ":" + link.targetId();
					if (visitedNodes.add(nextKey)) {
						frontier.add(new NodeKey(link.targetType(), link.targetId()));
					}
				}
				for (EntityLink link : findLinksTo(companyId, current.type(), current.id())) {
					if (seenLinkIds.add(link.id())) {
						collected.add(link);
					}
					String nextKey = link.sourceType().name() + ":" + link.sourceId();
					if (visitedNodes.add(nextKey)) {
						frontier.add(new NodeKey(link.sourceType(), link.sourceId()));
					}
				}
			}
		}
		return List.copyOf(collected);
	}

	@Override
	public ThreadSubscription upsertThreadSubscription(
		UUID companyId,
		UUID threadId,
		UUID taskId,
		UUID agentId,
		UUID runId,
		String acpSessionId,
		String branchName,
		SubscriptionMode mode,
		ChannelContext channelContext,
		Instant ttlExpiresAt
	) {
		SubscriptionMode effectiveMode = mode == null ? SubscriptionMode.ACTIVE : mode;
		ChannelContext effectiveChannel = channelContext == null ? ChannelContext.TASK_LOG : channelContext;
		Optional<ThreadSubscription> existing = threadId != null
			? findSubscriptionByThreadAndAgent(companyId, threadId, agentId)
			: (taskId != null ? findSubscriptionByTaskAndAgent(companyId, taskId, agentId) : Optional.empty());
		if (existing.isPresent()) {
			Record updated = db.fetchOne("""
				update shiftwork_work.thread_subscriptions
				set task_id = coalesce(?, task_id),
				    thread_id = coalesce(?, thread_id),
				    run_id = coalesce(?, run_id),
				    acp_session_id = coalesce(?, acp_session_id),
				    branch_name = coalesce(?, branch_name),
				    subscription_mode = ?,
				    channel_context = ?,
				    ttl_expires_at = coalesce(?, ttl_expires_at),
				    updated_at = CURRENT_TIMESTAMP
				where id = ?
				returning *
				""", taskId, threadId, runId, acpSessionId, branchName,
				effectiveMode.name(), effectiveChannel.name(), ttlExpiresAt, existing.get().id());
			return toThreadSubscription(updated);
		}
		UUID id = UUID.randomUUID();
		Record inserted = db.fetchOne("""
			insert into shiftwork_work.thread_subscriptions (
			  id, company_id, thread_id, task_id, agent_id, run_id, acp_session_id, branch_name,
			  subscription_mode, channel_context, ttl_expires_at
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			returning *
			""", id, companyId, threadId, taskId, agentId, runId, acpSessionId, branchName,
			effectiveMode.name(), effectiveChannel.name(), ttlExpiresAt);
		return toThreadSubscription(inserted);
	}

	@Override
	public List<ThreadSubscription> findActiveThreadSubscriptions(UUID companyId, UUID threadId, UUID taskId) {
		if (threadId != null && taskId != null) {
			return db.fetch("""
				select * from shiftwork_work.thread_subscriptions
				where company_id = ?
				  and subscription_mode = 'ACTIVE'
				  and (ttl_expires_at is null or ttl_expires_at > CURRENT_TIMESTAMP)
				  and (thread_id = ? or task_id = ?)
				order by updated_at desc
				""", companyId, threadId, taskId).map(this::toThreadSubscription);
		}
		if (threadId != null) {
			return db.fetch("""
				select * from shiftwork_work.thread_subscriptions
				where company_id = ?
				  and subscription_mode = 'ACTIVE'
				  and (ttl_expires_at is null or ttl_expires_at > CURRENT_TIMESTAMP)
				  and thread_id = ?
				order by updated_at desc
				""", companyId, threadId).map(this::toThreadSubscription);
		}
		if (taskId != null) {
			return db.fetch("""
				select * from shiftwork_work.thread_subscriptions
				where company_id = ?
				  and subscription_mode = 'ACTIVE'
				  and (ttl_expires_at is null or ttl_expires_at > CURRENT_TIMESTAMP)
				  and task_id = ?
				order by updated_at desc
				""", companyId, taskId).map(this::toThreadSubscription);
		}
		return List.of();
	}

	@Override
	public Optional<ThreadSubscription> findSubscriptionByThreadAndAgent(UUID companyId, UUID threadId, UUID agentId) {
		return db.fetchOptional("""
			select * from shiftwork_work.thread_subscriptions
			where company_id = ? and thread_id = ? and agent_id = ?
			""", companyId, threadId, agentId).map(this::toThreadSubscription);
	}

	@Override
	public Optional<ThreadSubscription> findSubscriptionByTaskAndAgent(UUID companyId, UUID taskId, UUID agentId) {
		return db.fetchOptional("""
			select * from shiftwork_work.thread_subscriptions
			where company_id = ? and task_id = ? and agent_id = ?
			""", companyId, taskId, agentId).map(this::toThreadSubscription);
	}

	@Override
	public void touchSubscriptionWoken(UUID subscriptionId, UUID newRunId) {
		db.execute("""
			update shiftwork_work.thread_subscriptions
			set run_id = coalesce(?, run_id),
			    last_woken_at = CURRENT_TIMESTAMP,
			    updated_at = CURRENT_TIMESTAMP
			where id = ?
			""", newRunId, subscriptionId);
	}

	@Override
	public void updateSubscriptionMode(UUID companyId, UUID subscriptionId, SubscriptionMode mode) {
		db.execute("""
			update shiftwork_work.thread_subscriptions
			set subscription_mode = ?,
			    updated_at = CURRENT_TIMESTAMP
			where company_id = ? and id = ?
			""", mode.name(), companyId, subscriptionId);
	}

	@Override
	public List<FeatureMilestone> upsertFeatureMilestones(
		UUID companyId,
		UUID taskId,
		UUID runId,
		List<FeatureMilestoneInput> items
	) {
		if (items == null || items.isEmpty()) {
			return listFeatureMilestonesByRun(companyId, runId);
		}
		for (int i = 0; i < items.size(); i++) {
			FeatureMilestoneInput item = items.get(i);
			UUID id = UUID.randomUUID();
			String stepsJson = json.writeValueAsString(item.steps() == null ? List.of() : item.steps());
			int order = item.sortOrder() > 0 ? item.sortOrder() : i + 1;
			db.execute("""
				insert into shiftwork_work.run_feature_milestones (
				  id, company_id, task_id, run_id, feature_key, category, description,
				  steps_json, passes, verified_commit_sha, sort_order
				) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?)
				on conflict (run_id, feature_key) do update set
				  category = excluded.category,
				  description = excluded.description,
				  steps_json = excluded.steps_json,
				  passes = excluded.passes,
				  verified_commit_sha = coalesce(excluded.verified_commit_sha, shiftwork_work.run_feature_milestones.verified_commit_sha),
				  sort_order = excluded.sort_order,
				  updated_at = CURRENT_TIMESTAMP
				""", id, companyId, taskId, runId, item.featureKey(),
				item.category() == null ? "functional" : item.category(),
				item.description(), stepsJson, item.passes(), item.verifiedCommitSha(), order);
		}
		return listFeatureMilestonesByRun(companyId, runId);
	}

	@Override
	public Optional<FeatureMilestone> updateFeatureMilestonePass(
		UUID companyId,
		UUID runId,
		String featureKey,
		boolean passes,
		String verifiedCommitSha
	) {
		return db.fetchOptional("""
			update shiftwork_work.run_feature_milestones
			set passes = ?,
			    verified_commit_sha = coalesce(?, verified_commit_sha),
			    updated_at = CURRENT_TIMESTAMP
			where company_id = ? and run_id = ? and feature_key = ?
			returning *
			""", passes, verifiedCommitSha, companyId, runId, featureKey).map(this::toFeatureMilestone);
	}

	@Override
	public List<FeatureMilestone> listFeatureMilestonesByRun(UUID companyId, UUID runId) {
		return db.fetch("""
			select * from shiftwork_work.run_feature_milestones
			where company_id = ? and run_id = ?
			order by sort_order asc, created_at asc
			""", companyId, runId).map(this::toFeatureMilestone);
	}

	@Override
	public List<FeatureMilestone> listFeatureMilestonesByTask(UUID companyId, UUID taskId) {
		return db.fetch("""
			select m.*
			  from shiftwork_work.run_feature_milestones m
			 where m.company_id = ? and m.task_id = ?
			   and m.run_id = (
			       select m2.run_id
			         from shiftwork_work.run_feature_milestones m2
			         left join shiftwork_work.task_runs r on r.id = m2.run_id
			        where m2.company_id = ? and m2.task_id = ?
			        order by coalesce(r.created_at, m2.created_at) desc, m2.created_at desc
			        limit 1
			   )
			 order by m.sort_order asc, m.created_at asc
			""", companyId, taskId, companyId, taskId).map(this::toFeatureMilestone);
	}

	@Override
	public void updateRunPhase4Metadata(
		UUID runId,
		RunExecutionMode executionMode,
		boolean initializerEnabled,
		String initScriptPath,
		ChannelContext channelContext
	) {
		db.execute("""
			update shiftwork_work.task_runs
			set execution_mode = coalesce(?, execution_mode),
			    initializer_enabled = ?,
			    init_script_path = coalesce(?, init_script_path),
			    channel_context = coalesce(?, channel_context)
			where id = ?
			""", executionMode == null ? null : executionMode.name(),
			initializerEnabled, initScriptPath,
			channelContext == null ? null : channelContext.name(), runId);
	}

	@Override
	public Optional<String> findRunInitScriptPath(UUID runId) {
		return db.fetchOptional("""
			select init_script_path from shiftwork_work.task_runs where id = ?
			""", runId).map(r -> r.get("init_script_path", String.class));
	}

	@Override
	public RouterDecision recordRouterDecision(
		UUID companyId,
		UUID threadId,
		UUID taskId,
		UUID messageId,
		EventFilterStage filterStage,
		RouterAction action,
		UUID targetAgentId,
		UUID triggeredRunId,
		String reason,
		boolean llmInvoked,
		int latencyMs
	) {
		UUID id = UUID.randomUUID();
		Record row = db.fetchOne("""
			insert into shiftwork_work.router_decisions (
			  id, company_id, thread_id, task_id, message_id, filter_stage, action,
			  target_agent_id, triggered_run_id, reason, llm_invoked, latency_ms
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			returning *
			""", id, companyId, threadId, taskId, messageId, filterStage.name(), action.name(),
			targetAgentId, triggeredRunId, reason == null ? "" : reason, llmInvoked, Math.max(0, latencyMs));
		return toRouterDecision(row);
	}

	@Override
	public List<RouterDecision> listRouterDecisions(UUID companyId, int limit) {
		int bounded = Math.max(1, Math.min(limit, 200));
		return db.fetch("""
			select * from shiftwork_work.router_decisions
			where company_id = ?
			order by created_at desc
			limit ?
			""", companyId, bounded).map(this::toRouterDecision);
	}

	@Override
	public SteeringCommand enqueueSteeringCommand(
		UUID companyId,
		UUID runId,
		SteeringCommandKind kind,
		String message,
		UUID senderUserId,
		boolean preserveWorktree
	) {
		UUID id = UUID.randomUUID();
		Record row = db.fetchOne("""
			insert into shiftwork_work.run_steering_queue (
			  id, company_id, run_id, kind, message, sender_user_id, status, preserve_worktree
			) values (?, ?, ?, ?, ?, ?, 'PENDING', ?)
			returning *
			""", id, companyId, runId, kind.name(), message == null ? "" : message, senderUserId, preserveWorktree);
		return toSteeringCommand(row);
	}

	@Override
	public List<SteeringCommand> listSteeringCommands(UUID companyId, UUID runId) {
		return db.fetch("""
			select * from shiftwork_work.run_steering_queue
			where company_id = ? and run_id = ?
			order by created_at asc
			""", companyId, runId).map(this::toSteeringCommand);
	}

	@Override
	public List<SteeringCommand> listPendingSteeringCommands(UUID runId) {
		return db.fetch("""
			select *
			  from shiftwork_work.run_steering_queue
			 where run_id = ? and status = 'PENDING'
			 order by created_at asc
			""", runId).map(this::toSteeringCommand);
	}

	@Override
	public List<SteeringCommand> listPendingSteeringCommandsForRuns(List<UUID> runIds) {
		if (runIds == null || runIds.isEmpty()) return List.of();
		return db.fetch("""
			select *
			  from shiftwork_work.run_steering_queue
			 where run_id = any(?) and status = 'PENDING'
			 order by created_at asc
			""", (Object) runIds.toArray(UUID[]::new)).map(this::toSteeringCommand);
	}

	@Override
	public List<SteeringCommand> claimPendingSteeringCommands(UUID runId) {
		return db.fetch("""
			update shiftwork_work.run_steering_queue
			set status = 'DELIVERED',
			    delivered_at = CURRENT_TIMESTAMP
			where run_id = ? and status = 'PENDING'
			returning *
			""", runId).map(this::toSteeringCommand);
	}

	@Override
	public void acknowledgeSteeringCommands(UUID runId, List<UUID> commandIds) {
		if (commandIds == null || commandIds.isEmpty()) return;
		db.execute("""
			update shiftwork_work.run_steering_queue
			   set status = 'DELIVERED',
			       delivered_at = coalesce(delivered_at, CURRENT_TIMESTAMP)
			 where run_id = ?
			   and id = any(?)
			   and status = 'PENDING'
			""", runId, commandIds.toArray(UUID[]::new));
	}

	@Override
	public void markSteeringCommandStatus(UUID commandId, SteeringCommandStatus status) {
		db.execute("""
			update shiftwork_work.run_steering_queue
			set status = ?,
			    delivered_at = coalesce(delivered_at, CURRENT_TIMESTAMP)
			where id = ?
			""", status.name(), commandId);
	}

	@Override
	public SpeculativeSession createSpeculativeSession(
		UUID companyId,
		UUID taskId,
		UUID parentRunId,
		UUID approvalId,
		UUID agentId,
		boolean readOnlyEnforced
	) {
		UUID id = UUID.randomUUID();
		Record row = db.fetchOne("""
			insert into shiftwork_work.speculative_sessions (
			  id, company_id, task_id, parent_run_id, approval_id, agent_id, status, read_only_enforced
			) values (?, ?, ?, ?, ?, ?, 'RUNNING', ?)
			returning *
			""", id, companyId, taskId, parentRunId, approvalId, agentId, readOnlyEnforced);
		return toSpeculativeSession(row);
	}

	@Override
	public Optional<SpeculativeSession> findSpeculativeSession(UUID companyId, UUID sessionId) {
		return db.fetchOptional("""
			select * from shiftwork_work.speculative_sessions
			where company_id = ? and id = ?
			""", companyId, sessionId).map(this::toSpeculativeSession);
	}

	@Override
	public List<SpeculativeSession> listSpeculativeSessionsByParentRun(UUID companyId, UUID parentRunId) {
		return db.fetch("""
			select * from shiftwork_work.speculative_sessions
			where company_id = ? and parent_run_id = ?
			order by created_at desc
			""", companyId, parentRunId).map(this::toSpeculativeSession);
	}

	@Override
	public Optional<SpeculativeSession> completeSpeculativeSession(
		UUID companyId,
		UUID sessionId,
		SpeculativeSessionStatus status,
		String findingsSummary,
		List<String> blockedAttempts
	) {
		String blockedJson = json.writeValueAsString(blockedAttempts == null ? List.of() : blockedAttempts);
		return db.fetchOptional("""
			update shiftwork_work.speculative_sessions
			set status = ?,
			    findings_summary = ?,
			    blocked_attempts_json = cast(? as jsonb),
			    completed_at = CURRENT_TIMESTAMP
			where company_id = ? and id = ?
			returning *
			""", status.name(), findingsSummary == null ? "" : findingsSummary, blockedJson, companyId, sessionId)
			.map(this::toSpeculativeSession);
	}

	private EntityLink toEntityLink(Record r) {
		return new EntityLink(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			EntityLinkType.valueOf(r.get("source_type", String.class)),
			r.get("source_id", String.class),
			EntityLinkType.valueOf(r.get("target_type", String.class)),
			r.get("target_id", String.class),
			r.get("relation", String.class),
			readJson(r.get("metadata_json"), MAP_TYPE, Map.of()),
			EntityActorType.valueOf(r.get("created_by_type", String.class)),
			r.get("created_by_id", UUID.class),
			r.get("created_at", Instant.class)
		);
	}

	private ThreadSubscription toThreadSubscription(Record r) {
		return new ThreadSubscription(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("thread_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("agent_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("acp_session_id", String.class),
			r.get("branch_name", String.class),
			SubscriptionMode.valueOf(r.get("subscription_mode", String.class)),
			ChannelContext.valueOf(r.get("channel_context", String.class)),
			r.get("ttl_expires_at", Instant.class),
			r.get("last_woken_at", Instant.class),
			r.get("created_at", Instant.class),
			r.get("updated_at", Instant.class)
		);
	}

	private FeatureMilestone toFeatureMilestone(Record r) {
		return new FeatureMilestone(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("feature_key", String.class),
			r.get("category", String.class),
			r.get("description", String.class),
			readJson(r.get("steps_json"), STRING_LIST, List.of()),
			Boolean.TRUE.equals(r.get("passes", Boolean.class)),
			r.get("verified_commit_sha", String.class),
			r.get("sort_order", Integer.class),
			r.get("created_at", Instant.class),
			r.get("updated_at", Instant.class)
		);
	}

	private RouterDecision toRouterDecision(Record r) {
		return new RouterDecision(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("thread_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("message_id", UUID.class),
			EventFilterStage.valueOf(r.get("filter_stage", String.class)),
			RouterAction.valueOf(r.get("action", String.class)),
			r.get("target_agent_id", UUID.class),
			r.get("triggered_run_id", UUID.class),
			r.get("reason", String.class),
			Boolean.TRUE.equals(r.get("llm_invoked", Boolean.class)),
			r.get("latency_ms", Integer.class),
			r.get("created_at", Instant.class)
		);
	}

	private SteeringCommand toSteeringCommand(Record r) {
		return new SteeringCommand(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("run_id", UUID.class),
			SteeringCommandKind.valueOf(r.get("kind", String.class)),
			r.get("message", String.class),
			r.get("sender_user_id", UUID.class),
			SteeringCommandStatus.valueOf(r.get("status", String.class)),
			Boolean.TRUE.equals(r.get("preserve_worktree", Boolean.class)),
			r.get("created_at", Instant.class),
			r.get("delivered_at", Instant.class)
		);
	}

	private SpeculativeSession toSpeculativeSession(Record r) {
		return new SpeculativeSession(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("parent_run_id", UUID.class),
			r.get("approval_id", UUID.class),
			r.get("agent_id", UUID.class),
			SpeculativeSessionStatus.valueOf(r.get("status", String.class)),
			Boolean.TRUE.equals(r.get("read_only_enforced", Boolean.class)),
			r.get("findings_summary", String.class),
			readJson(r.get("blocked_attempts_json"), STRING_LIST, List.of()),
			r.get("created_at", Instant.class),
			r.get("completed_at", Instant.class)
		);
	}

	private <T> T readJson(Object raw, TypeReference<T> type, T fallback) {
		if (raw == null) return fallback;
		String text = raw instanceof JSONB jsonb ? jsonb.data() : raw.toString();
		if (text == null || text.isBlank()) return fallback;
		try {
			return json.readValue(text, type);
		} catch (RuntimeException ex) {
			return fallback;
		}
	}
}
