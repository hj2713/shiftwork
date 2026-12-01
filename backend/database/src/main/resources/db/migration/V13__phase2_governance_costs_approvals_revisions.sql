-- Phase 2: Emergency Kill Switch, Hierarchy, Working Hours, Costs/Budgets, Approvals, Revisions, Working Memory, and Secret Bindings.

ALTER TABLE shiftwork_company.companies
    ADD COLUMN emergency_paused_at TIMESTAMPTZ,
    ADD COLUMN emergency_paused_reason VARCHAR(500),
    ADD COLUMN emergency_paused_by_user_id UUID REFERENCES shiftwork_auth.users (id);

ALTER TABLE shiftwork_agent.agents
    ADD COLUMN reports_to_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL;

CREATE INDEX agents_by_manager ON shiftwork_agent.agents (company_id, reports_to_agent_id)
    WHERE reports_to_agent_id IS NOT NULL;

ALTER TABLE shiftwork_agent.agent_schedules
    ADD COLUMN timezone VARCHAR(64),
    ADD COLUMN shift_start_local VARCHAR(5),
    ADD COLUMN shift_end_local VARCHAR(5);

CREATE TABLE shiftwork_work.ledger_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    sequence INTEGER NOT NULL DEFAULT 1 CHECK (sequence >= 1),
    ledger_event_key VARCHAR(120) NOT NULL UNIQUE,
    billing_model TEXT NOT NULL CHECK (billing_model IN (
        'API_METERED', 'SUBSCRIPTION_ALLOWANCE', 'LOCAL_BYO', 'MANUAL_UNKNOWN'
    )),
    provider TEXT NOT NULL CHECK (provider IN ('OPENAI', 'ANTHROPIC', 'GEMINI', 'CUSTOM_OPENAI_COMPATIBLE', 'MANUAL')),
    model_id VARCHAR(120),
    input_tokens BIGINT,
    cached_input_tokens BIGINT,
    output_tokens BIGINT,
    estimated_cost_usd NUMERIC(12, 6),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (run_id, sequence),
    CONSTRAINT ledger_events_cost_null_unless_metered CHECK (
        billing_model = 'API_METERED' OR estimated_cost_usd IS NULL
    )
);

CREATE INDEX ledger_events_by_company_agent_time
    ON shiftwork_work.ledger_events (company_id, agent_id, occurred_at DESC);

CREATE TABLE shiftwork_work.budgets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    scope_type TEXT NOT NULL CHECK (scope_type IN ('COMPANY', 'USER', 'AGENT', 'DEPARTMENT')),
    scope_id UUID NOT NULL,
    monthly_limit_usd NUMERIC(12, 2) CHECK (monthly_limit_usd IS NULL OR monthly_limit_usd > 0),
    warn_pct INTEGER NOT NULL DEFAULT 80 CHECK (warn_pct >= 1 AND warn_pct <= 100),
    hard_pause_pct INTEGER NOT NULL DEFAULT 100 CHECK (hard_pause_pct >= 1 AND hard_pause_pct <= 100),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, scope_type, scope_id),
    CHECK (warn_pct <= hard_pause_pct)
);

CREATE TABLE shiftwork_work.approvals (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    action_kind TEXT NOT NULL CHECK (action_kind IN (
        'ACTIVATE_AGENT', 'EXTERNAL_SEND', 'PUBLISH_DOC', 'EXECUTE_PLAN', 'SPEND_OVERRIDE'
    )),
    summary VARCHAR(500) NOT NULL,
    payload_diff_json JSONB,
    risk_tier VARCHAR(32) NOT NULL DEFAULT 'MEDIUM',
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED')),
    requested_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    decision_note VARCHAR(500),
    decided_at TIMESTAMPTZ
);

CREATE INDEX approvals_by_company_status
    ON shiftwork_work.approvals (company_id, status, requested_at DESC);

CREATE TABLE shiftwork_work.document_revisions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id UUID NOT NULL REFERENCES shiftwork_work.company_documents (id) ON DELETE CASCADE,
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    version INTEGER NOT NULL CHECK (version >= 1),
    title VARCHAR(200) NOT NULL,
    content TEXT NOT NULL DEFAULT '',
    author_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    author_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    source_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    author_label VARCHAR(160),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (document_id, version)
);

INSERT INTO shiftwork_work.document_revisions (document_id, company_id, version, title, content, author_user_id, author_agent_id, source_run_id, author_label, created_at)
SELECT d.id, d.company_id, d.version, d.title, d.content, d.created_by_user_id, d.created_by_agent_id, d.source_run_id,
       coalesce(a.name, u.display_name, u.email), d.updated_at
  FROM shiftwork_work.company_documents d
  LEFT JOIN shiftwork_auth.users u ON u.id = d.created_by_user_id
  LEFT JOIN shiftwork_agent.agents a ON a.id = d.created_by_agent_id;

CREATE TABLE shiftwork_agent.agent_instruction_revisions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    file_id UUID NOT NULL REFERENCES shiftwork_agent.agent_instruction_files (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    version INTEGER NOT NULL CHECK (version >= 1),
    file_name VARCHAR(120) NOT NULL,
    content TEXT NOT NULL DEFAULT '',
    author_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    author_label VARCHAR(160),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (file_id, version)
);

INSERT INTO shiftwork_agent.agent_instruction_revisions (file_id, agent_id, version, file_name, content, author_user_id, author_label, created_at)
SELECT f.id, f.agent_id, f.version, f.file_name, f.content, f.updated_by_user_id,
       coalesce(u.display_name, u.email), f.updated_at
  FROM shiftwork_agent.agent_instruction_files f
  LEFT JOIN shiftwork_auth.users u ON u.id = f.updated_by_user_id;

CREATE TABLE shiftwork_agent.agent_memories (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    memory_key VARCHAR(120) NOT NULL CHECK (btrim(memory_key) <> ''),
    content TEXT NOT NULL DEFAULT '',
    updated_by_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (agent_id, memory_key)
);

CREATE TABLE shiftwork_agent.agent_secrets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    owner_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id),
    alias VARCHAR(80) NOT NULL CHECK (alias ~ '^[A-Za-z_][A-Za-z0-9_]{1,79}$'),
    encrypted_value BYTEA NOT NULL,
    value_iv BYTEA NOT NULL,
    value_last4 VARCHAR(8) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (agent_id, alias)
);
