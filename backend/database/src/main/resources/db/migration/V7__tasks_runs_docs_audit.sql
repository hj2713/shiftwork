CREATE SCHEMA shiftwork_work;
REVOKE ALL ON SCHEMA shiftwork_work FROM PUBLIC;

CREATE TABLE shiftwork_company.company_counters (
    company_id UUID PRIMARY KEY REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    next_task_seq INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE shiftwork_work.tasks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_key VARCHAR(32) NOT NULL,
    title VARCHAR(240) NOT NULL CHECK (btrim(title) <> ''),
    description TEXT,
    status TEXT NOT NULL DEFAULT 'TODO'
        CHECK (status IN ('BACKLOG', 'TODO', 'IN_PROGRESS', 'IN_REVIEW', 'BLOCKED', 'DONE', 'CANCELLED')),
    priority TEXT NOT NULL DEFAULT 'MEDIUM'
        CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    assigned_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    created_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    active_run_id UUID, -- FK added after task_runs
    override_connection_id UUID REFERENCES shiftwork_runtime.ai_connections (id) ON DELETE SET NULL,
    due_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, task_key)
);

CREATE INDEX tasks_by_company_status ON shiftwork_work.tasks (company_id, status, updated_at DESC);
CREATE INDEX tasks_by_agent ON shiftwork_work.tasks (assigned_agent_id, status);

CREATE TABLE shiftwork_work.task_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL, -- nullable for TEST runs
    trigger_kind TEXT NOT NULL CHECK (trigger_kind IN ('ON_DEMAND', 'SCHEDULED', 'HANDOFF', 'RETRY', 'TEST')),
    status TEXT NOT NULL CHECK (status IN (
        'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL',
        'RUNNING', 'AWAITING_APPROVAL', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT'
    )),
    failure_kind TEXT CHECK (failure_kind IS NULL OR failure_kind IN (
        'AUTH_EXPIRED', 'POLICY_OR_TIER_BLOCKED', 'QUOTA_EXHAUSTED', 'RATE_LIMITED_WINDOW',
        'RETRYABLE_TRANSIENT', 'CAPABILITY_UNSUPPORTED', 'RUNNER_OFFLINE', 'BUDGET_EXCEEDED',
        'CONTEXT_TOO_LONG', 'CONTENT_FILTERED', 'CANCELLED', 'UNKNOWN'
    )),
    connection_id UUID REFERENCES shiftwork_runtime.ai_connections (id) ON DELETE SET NULL,
    runner_id UUID REFERENCES shiftwork_runtime.local_runners (id) ON DELETE SET NULL,
    target_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    provider TEXT NOT NULL CHECK (provider IN ('OPENAI', 'ANTHROPIC', 'GEMINI', 'CUSTOM_OPENAI_COMPATIBLE', 'MANUAL')),
    auth_kind TEXT NOT NULL CHECK (auth_kind IN (
        'LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY', 'SERVER_API_KEY', 'CLOUD_SIWC_OAUTH', 'MANUAL_HANDOFF'
    )),
    billing_model TEXT NOT NULL CHECK (billing_model IN (
        'API_METERED', 'SUBSCRIPTION_ALLOWANCE', 'LOCAL_BYO', 'MANUAL_UNKNOWN'
    )),
    model_id VARCHAR(120),
    prompt_snapshot_hash CHAR(64),
    packet_payload JSONB, -- Shiftwork Packet for Manual Handoff or Runner payload
    summary VARCHAR(1000),
    output_text TEXT,
    failure_message VARCHAR(1000),
    input_tokens BIGINT,
    cached_input_tokens BIGINT,
    output_tokens BIGINT,
    estimated_cost_usd NUMERIC(12, 6), -- STRICTLY NULL unless billing_model = 'API_METERED'
    cancel_requested BOOLEAN NOT NULL DEFAULT FALSE,
    requested_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    claimed_at TIMESTAMPTZ,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT task_runs_cost_null_unless_metered CHECK (
        billing_model = 'API_METERED' OR estimated_cost_usd IS NULL
    )
);

-- RUN-02: Guarantees at most one active run per task at the database layer.
CREATE UNIQUE INDEX task_runs_one_active_per_task
    ON shiftwork_work.task_runs (task_id)
    WHERE task_id IS NOT NULL AND status IN (
        'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL'
    );

CREATE INDEX task_runs_by_agent_recent ON shiftwork_work.task_runs (agent_id, created_at DESC);
CREATE INDEX task_runs_pending_runner ON shiftwork_work.task_runs (target_user_id, status, created_at)
    WHERE status IN ('QUEUED', 'AWAITING_LOCAL_RUNNER');

ALTER TABLE shiftwork_work.tasks
    ADD CONSTRAINT tasks_active_run_fk
    FOREIGN KEY (active_run_id) REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL;

CREATE TABLE shiftwork_work.run_events (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    sequence INTEGER NOT NULL CHECK (sequence >= 1),
    event_type VARCHAR(40) NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (run_id, sequence)
);

CREATE TABLE shiftwork_work.company_documents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    title VARCHAR(200) NOT NULL CHECK (btrim(title) <> ''),
    slug VARCHAR(200) NOT NULL,
    content TEXT NOT NULL DEFAULT '',
    created_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    created_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    source_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, slug)
);

CREATE INDEX company_documents_by_company ON shiftwork_work.company_documents (company_id, updated_at DESC);

CREATE TABLE shiftwork_work.audit_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    actor_type TEXT NOT NULL CHECK (actor_type IN ('USER', 'AGENT', 'RUNNER', 'SYSTEM')),
    actor_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    action_code VARCHAR(100) NOT NULL,
    entity_type VARCHAR(60) NOT NULL,
    entity_id UUID,
    summary VARCHAR(500) NOT NULL,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX audit_events_by_agent ON shiftwork_work.audit_events (agent_id, created_at DESC);
CREATE INDEX audit_events_by_company ON shiftwork_work.audit_events (company_id, created_at DESC);
