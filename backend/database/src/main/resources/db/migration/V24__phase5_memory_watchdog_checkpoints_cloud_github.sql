-- Phase 5: 3-Tier Memory, Proactive Recall, Learned Skills, Dreaming,
-- Independent Progress Watchdog, Neutral git write-tree Checkpoints,
-- Cloud Sandbox Jobs, and Opt-In GitHub App (EXT-01).

ALTER TABLE shiftwork_work.entity_links
    DROP CONSTRAINT IF EXISTS entity_links_source_type_check;
ALTER TABLE shiftwork_work.entity_links
    DROP CONSTRAINT IF EXISTS entity_links_target_type_check;

ALTER TABLE shiftwork_work.entity_links
    ADD CONSTRAINT entity_links_source_type_check
    CHECK (source_type IN ('TASK', 'RUN', 'THREAD', 'MESSAGE', 'COMMIT', 'ARTIFACT', 'DOCUMENT', 'MEMORY', 'SKILL'));

ALTER TABLE shiftwork_work.entity_links
    ADD CONSTRAINT entity_links_target_type_check
    CHECK (target_type IN ('TASK', 'RUN', 'THREAD', 'MESSAGE', 'COMMIT', 'ARTIFACT', 'DOCUMENT', 'MEMORY', 'SKILL'));

CREATE TABLE shiftwork_agent.memory_records (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    tier TEXT NOT NULL CHECK (tier IN ('CORE', 'EPISODIC', 'ARCHIVAL')),
    scope TEXT NOT NULL CHECK (scope IN ('AGENT', 'TASK', 'COMPANY')),
    memory_key VARCHAR(160) NOT NULL,
    title VARCHAR(200) NOT NULL DEFAULT '',
    content TEXT NOT NULL,
    byte_size INTEGER NOT NULL DEFAULT 0,
    tags_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    importance INTEGER NOT NULL DEFAULT 50 CHECK (importance BETWEEN 0 AND 100),
    confidence DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    pinned BOOLEAN NOT NULL DEFAULT FALSE,
    access_count INTEGER NOT NULL DEFAULT 0,
    last_accessed_at TIMESTAMPTZ,
    source_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    source_commit_sha VARCHAR(64),
    superseded_by_id UUID REFERENCES shiftwork_agent.memory_records (id) ON DELETE SET NULL,
    archived_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX memory_records_active_unique
    ON shiftwork_agent.memory_records (
        company_id,
        COALESCE(agent_id, '00000000-0000-0000-0000-000000000000'::uuid),
        tier,
        scope,
        memory_key
    )
    WHERE archived_at IS NULL;

CREATE INDEX memory_records_lookup
    ON shiftwork_agent.memory_records (company_id, tier, archived_at, pinned DESC, importance DESC, updated_at DESC);

CREATE TABLE shiftwork_agent.learned_skills (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    slug VARCHAR(120) NOT NULL,
    title VARCHAR(200) NOT NULL,
    summary TEXT NOT NULL DEFAULT '',
    skill_markdown TEXT NOT NULL,
    trigger_keywords JSONB NOT NULL DEFAULT '[]'::jsonb,
    confidence DOUBLE PRECISION NOT NULL DEFAULT 0.8,
    verified_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    usage_count INTEGER NOT NULL DEFAULT 0,
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('CANDIDATE', 'ACTIVE', 'ARCHIVED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, slug)
);

CREATE INDEX learned_skills_by_company
    ON shiftwork_agent.learned_skills (company_id, status, usage_count DESC, updated_at DESC);

CREATE TABLE shiftwork_agent.dreaming_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    trigger_kind TEXT NOT NULL CHECK (trigger_kind IN ('SCHEDULED', 'MANUAL', 'IDLE')),
    memories_scanned INTEGER NOT NULL DEFAULT 0,
    duplicates_merged INTEGER NOT NULL DEFAULT 0,
    memories_archived INTEGER NOT NULL DEFAULT 0,
    skills_proposed INTEGER NOT NULL DEFAULT 0,
    doc_proposals_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    summary TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX dreaming_runs_by_company
    ON shiftwork_agent.dreaming_runs (company_id, created_at DESC);

CREATE TABLE shiftwork_work.run_memory_injections (
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    item_kind TEXT NOT NULL CHECK (item_kind IN ('MEMORY', 'SKILL')),
    item_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (run_id, item_kind, item_id)
);

CREATE TABLE shiftwork_work.run_checkpoints (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    turn_number INTEGER NOT NULL DEFAULT 0,
    tree_sha VARCHAR(64) NOT NULL,
    base_commit_sha VARCHAR(64),
    engine_id VARCHAR(64) NOT NULL DEFAULT '',
    feature_milestones_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    handoff_summary TEXT NOT NULL DEFAULT '',
    workspace_bundle_key TEXT,
    tokens_used BIGINT NOT NULL DEFAULT 0,
    cost_cents NUMERIC(12, 4) NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX run_checkpoints_by_run
    ON shiftwork_work.run_checkpoints (run_id, turn_number DESC, created_at DESC);

CREATE TABLE shiftwork_work.watchdog_interventions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    trigger_kind TEXT NOT NULL CHECK (trigger_kind IN ('NO_PROGRESS_LOOP', 'BUDGET_BURN', 'GOAL_DRIFT')),
    action_taken TEXT NOT NULL CHECK (action_taken IN ('STEER_HINT', 'ESCALATE_PAUSE', 'HALT_SNAPSHOT')),
    details_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    checkpoint_id UUID REFERENCES shiftwork_work.run_checkpoints (id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX watchdog_interventions_by_run
    ON shiftwork_work.watchdog_interventions (run_id, created_at DESC);

ALTER TABLE shiftwork_work.task_runs
    DROP CONSTRAINT IF EXISTS task_runs_failure_kind_check;

ALTER TABLE shiftwork_work.task_runs
    ADD CONSTRAINT task_runs_failure_kind_check
    CHECK (failure_kind IS NULL OR failure_kind IN (
        'AUTH_EXPIRED', 'POLICY_OR_TIER_BLOCKED', 'QUOTA_EXHAUSTED', 'RATE_LIMITED_WINDOW',
        'RETRYABLE_TRANSIENT', 'CAPABILITY_UNSUPPORTED', 'RUNNER_OFFLINE', 'BUDGET_EXCEEDED',
        'CONTEXT_TOO_LONG', 'CONTENT_FILTERED', 'WATCHDOG_HALTED', 'CANCELLED', 'UNKNOWN'
    ));

ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN IF NOT EXISTS execution_target TEXT NOT NULL DEFAULT 'LOCAL_OR_SERVER'
        CHECK (execution_target IN ('LOCAL_OR_SERVER', 'LOCAL_RUNNER', 'SERVER_HOST', 'CLOUD_SANDBOX')),
    ADD COLUMN IF NOT EXISTS fallback_engine_id VARCHAR(64),
    ADD COLUMN IF NOT EXISTS latest_checkpoint_id UUID REFERENCES shiftwork_work.run_checkpoints (id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS mid_run_tokens_used BIGINT NOT NULL DEFAULT 0;

ALTER TABLE shiftwork_agent.agents
    ADD COLUMN IF NOT EXISTS fallback_engine_id VARCHAR(64),
    ADD COLUMN IF NOT EXISTS preferred_execution_target TEXT NOT NULL DEFAULT 'AUTO'
        CHECK (preferred_execution_target IN ('AUTO', 'LOCAL_RUNNER', 'CLOUD_SANDBOX'));

CREATE TABLE shiftwork_work.cloud_sandbox_jobs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    provider_name VARCHAR(64) NOT NULL DEFAULT 'EPHEMERAL_CONTAINER',
    sandbox_ref VARCHAR(160),
    auth_kind VARCHAR(64) NOT NULL,
    status TEXT NOT NULL DEFAULT 'PROVISIONING'
        CHECK (status IN ('PROVISIONING', 'RUNNING', 'SYNCING', 'COMPLETED', 'FAILED', 'DESTROYED')),
    input_bundle_key TEXT,
    output_bundle_key TEXT,
    error_message TEXT,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (run_id)
);

CREATE INDEX cloud_sandbox_jobs_by_company
    ON shiftwork_work.cloud_sandbox_jobs (company_id, status, created_at DESC);

CREATE TABLE shiftwork_company.github_app_installations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    installation_id BIGINT NOT NULL,
    account_login VARCHAR(120) NOT NULL DEFAULT '',
    account_type VARCHAR(40) NOT NULL DEFAULT 'User',
    repo_full_name VARCHAR(200),
    default_base_branch VARCHAR(120) NOT NULL DEFAULT 'main',
    open_pr_on_approve BOOLEAN NOT NULL DEFAULT TRUE,
    auto_push_run_branches BOOLEAN NOT NULL DEFAULT TRUE,
    allowed_actions_json JSONB NOT NULL DEFAULT '["READ_REPO","CREATE_BRANCH","OPEN_PR"]'::jsonb,
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISCONNECTED')),
    installed_by_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id)
);
