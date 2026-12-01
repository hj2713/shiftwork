CREATE SCHEMA shiftwork_agent;
REVOKE ALL ON SCHEMA shiftwork_agent FROM PUBLIC;

CREATE TABLE shiftwork_agent.agents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    responsible_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id),
    name VARCHAR(120) NOT NULL CHECK (btrim(name) <> ''),
    slug VARCHAR(80) NOT NULL CHECK (btrim(slug) <> ''),
    job_title VARCHAR(120) NOT NULL CHECK (btrim(job_title) <> ''),
    role_type VARCHAR(60) NOT NULL DEFAULT 'GENERAL' CHECK (btrim(role_type) <> ''),
    department VARCHAR(80),
    bio VARCHAR(4000),
    status TEXT NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'PAUSED', 'ONBOARDING', 'ARCHIVED')),
    is_lead BOOLEAN NOT NULL DEFAULT FALSE,
    avatar_character_version VARCHAR(32) NOT NULL DEFAULT 'cap-v1',
    avatar_palette_id VARCHAR(40) NOT NULL DEFAULT 'tangerine-cobalt',
    preferred_provider TEXT NOT NULL DEFAULT 'OPENAI'
        CHECK (preferred_provider IN ('OPENAI', 'ANTHROPIC', 'GEMINI', 'CUSTOM_OPENAI_COMPATIBLE', 'MANUAL')),
    model_id VARCHAR(120) DEFAULT 'gpt-5-codex',
    thinking_effort TEXT NOT NULL DEFAULT 'AUTO'
        CHECK (thinking_effort IN ('AUTO', 'LOW', 'MEDIUM', 'HIGH')),
    preferred_auth_kind TEXT,
    use_responsible_user_default BOOLEAN NOT NULL DEFAULT TRUE,
    runner_id UUID,
    override_connection_id UUID, -- FK added in V6 after ai_connections exists
    web_search_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    timeout_sec INTEGER NOT NULL DEFAULT 300 CHECK (timeout_sec >= 0 AND timeout_sec <= 3600),
    grace_sec INTEGER NOT NULL DEFAULT 15 CHECK (grace_sec >= 0 AND grace_sec <= 120),
    permissions_json JSONB NOT NULL DEFAULT '{"canPublishDocs":true,"canEditDocs":true,"canCreateTasks":true,"canAssignTasksWithinCompany":true,"canWebSearch":false,"requireApprovalForExternalSend":true,"requireApprovalForDocPublish":false,"allowedEgressDomains":[]}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, slug)
);

CREATE INDEX agents_by_company ON shiftwork_agent.agents (company_id, created_at DESC);
CREATE INDEX agents_by_responsible_user ON shiftwork_agent.agents (responsible_user_id, company_id);

CREATE TABLE shiftwork_agent.agent_instruction_files (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    file_name VARCHAR(120) NOT NULL CHECK (btrim(file_name) <> ''),
    is_root BOOLEAN NOT NULL DEFAULT FALSE,
    content TEXT NOT NULL DEFAULT '',
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    updated_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (agent_id, file_name)
);

CREATE UNIQUE INDEX agent_instruction_files_one_root
    ON shiftwork_agent.agent_instruction_files (agent_id) WHERE is_root = TRUE;

CREATE TABLE shiftwork_agent.agent_schedules (
    agent_id UUID PRIMARY KEY REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    interval_sec INTEGER NOT NULL DEFAULT 300 CHECK (interval_sec >= 30 AND interval_sec <= 86400),
    wake_on_demand BOOLEAN NOT NULL DEFAULT TRUE,
    cooldown_sec INTEGER NOT NULL DEFAULT 10 CHECK (cooldown_sec >= 0 AND cooldown_sec <= 3600),
    max_concurrent_runs INTEGER NOT NULL DEFAULT 1 CHECK (max_concurrent_runs >= 1 AND max_concurrent_runs <= 20),
    skip_when_no_actionable_work BOOLEAN NOT NULL DEFAULT TRUE,
    next_run_at TIMESTAMPTZ,
    last_dispatched_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX agent_schedules_due ON shiftwork_agent.agent_schedules (next_run_at)
    WHERE enabled = TRUE;
