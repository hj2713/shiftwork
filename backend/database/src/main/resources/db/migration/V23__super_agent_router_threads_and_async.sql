-- Phase 4: Super-Agent Router, 2-Stage Event Filter, Reference Graph,
-- Thread Subscriptions, Initializer Milestones, Full-Duplex Steer/Stop, and Read-Only Speculative Execution.

CREATE TABLE shiftwork_work.entity_links (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    source_type TEXT NOT NULL CHECK (source_type IN ('TASK', 'RUN', 'THREAD', 'MESSAGE', 'COMMIT', 'ARTIFACT', 'DOCUMENT')),
    source_id VARCHAR(200) NOT NULL,
    target_type TEXT NOT NULL CHECK (target_type IN ('TASK', 'RUN', 'THREAD', 'MESSAGE', 'COMMIT', 'ARTIFACT', 'DOCUMENT')),
    target_id VARCHAR(200) NOT NULL,
    relation VARCHAR(64) NOT NULL,
    metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_by_type TEXT NOT NULL DEFAULT 'SYSTEM' CHECK (created_by_type IN ('USER', 'AGENT', 'SYSTEM')),
    created_by_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, source_type, source_id, target_type, target_id, relation)
);

CREATE INDEX entity_links_by_source
    ON shiftwork_work.entity_links (company_id, source_type, source_id);

CREATE INDEX entity_links_by_target
    ON shiftwork_work.entity_links (company_id, target_type, target_id);

CREATE TABLE shiftwork_work.thread_subscriptions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    thread_id UUID REFERENCES shiftwork_work.chat_threads (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    acp_session_id VARCHAR(200),
    branch_name VARCHAR(255),
    subscription_mode TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (subscription_mode IN ('ACTIVE', 'PAUSED', 'MUTED')),
    channel_context TEXT NOT NULL DEFAULT 'TASK_LOG' CHECK (channel_context IN ('CHAT_CHANNEL', 'TASK_LOG')),
    ttl_expires_at TIMESTAMPTZ,
    last_woken_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX thread_subscriptions_unique_thread_agent
    ON shiftwork_work.thread_subscriptions (company_id, thread_id, agent_id)
    WHERE thread_id IS NOT NULL;

CREATE UNIQUE INDEX thread_subscriptions_unique_task_agent
    ON shiftwork_work.thread_subscriptions (company_id, task_id, agent_id)
    WHERE task_id IS NOT NULL;

CREATE INDEX thread_subscriptions_by_company_active
    ON shiftwork_work.thread_subscriptions (company_id, subscription_mode, updated_at DESC);

CREATE TABLE shiftwork_work.run_feature_milestones (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    feature_key VARCHAR(120) NOT NULL,
    category VARCHAR(64) NOT NULL DEFAULT 'functional',
    description TEXT NOT NULL,
    steps_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    passes BOOLEAN NOT NULL DEFAULT FALSE,
    verified_commit_sha VARCHAR(64),
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (run_id, feature_key)
);

CREATE INDEX run_feature_milestones_by_task
    ON shiftwork_work.run_feature_milestones (company_id, task_id, sort_order, created_at ASC);

CREATE INDEX run_feature_milestones_by_run
    ON shiftwork_work.run_feature_milestones (run_id, sort_order, created_at ASC);

CREATE TABLE shiftwork_work.router_decisions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    thread_id UUID REFERENCES shiftwork_work.chat_threads (id) ON DELETE SET NULL,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    message_id UUID,
    filter_stage TEXT NOT NULL CHECK (filter_stage IN ('STAGE_1_DETERMINISTIC', 'STAGE_2_SEMANTIC')),
    action TEXT NOT NULL CHECK (action IN ('IGNORE', 'ANSWER_DIRECTLY', 'ROUTE_TO_SUBSCRIBER', 'DISPATCH_WORKER_RUN')),
    target_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    triggered_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    reason TEXT NOT NULL DEFAULT '',
    llm_invoked BOOLEAN NOT NULL DEFAULT FALSE,
    latency_ms INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX router_decisions_by_company
    ON shiftwork_work.router_decisions (company_id, created_at DESC);

CREATE TABLE shiftwork_work.run_steering_queue (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('STEER', 'STOP')),
    message TEXT NOT NULL DEFAULT '',
    sender_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'DELIVERED', 'APPLIED', 'CANCELLED')),
    preserve_worktree BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered_at TIMESTAMPTZ
);

CREATE INDEX run_steering_queue_by_run
    ON shiftwork_work.run_steering_queue (run_id, status, created_at ASC);

CREATE TABLE shiftwork_work.speculative_sessions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE CASCADE,
    parent_run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    approval_id UUID REFERENCES shiftwork_work.approvals (id) ON DELETE SET NULL,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    status TEXT NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING', 'COMPLETED', 'BLOCKED_MUTATION', 'CANCELLED', 'CONSUMED')),
    read_only_enforced BOOLEAN NOT NULL DEFAULT TRUE,
    findings_summary TEXT NOT NULL DEFAULT '',
    blocked_attempts_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ
);

CREATE INDEX speculative_sessions_by_parent_run
    ON shiftwork_work.speculative_sessions (company_id, parent_run_id, created_at DESC);

ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN execution_mode TEXT NOT NULL DEFAULT 'WORKER' CHECK (execution_mode IN ('WORKER', 'ROUTER', 'INITIALIZER', 'SPECULATIVE')),
    ADD COLUMN initializer_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN init_script_path VARCHAR(255),
    ADD COLUMN channel_context TEXT NOT NULL DEFAULT 'TASK_LOG' CHECK (channel_context IN ('CHAT_CHANNEL', 'TASK_LOG'));
