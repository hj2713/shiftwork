ALTER TABLE shiftwork_agent.agents
    ADD COLUMN permissions_version INTEGER NOT NULL DEFAULT 1;

CREATE TABLE shiftwork_work.chat_threads (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    owner_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    thread_kind TEXT NOT NULL CHECK (thread_kind IN ('AGENT_DM', 'COMPANY_CHANNEL', 'TASK_THREAD')),
    primary_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    title VARCHAR(160) NOT NULL CHECK (btrim(title) <> ''),
    next_seq BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX chat_threads_by_company_updated
    ON shiftwork_work.chat_threads (company_id, updated_at DESC);

CREATE INDEX chat_threads_by_dm_agent
    ON shiftwork_work.chat_threads (company_id, primary_agent_id, owner_user_id);

CREATE TABLE shiftwork_work.chat_thread_participants (
    thread_id UUID NOT NULL REFERENCES shiftwork_work.chat_threads (id) ON DELETE CASCADE,
    company_id UUID NOT NULL,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    joined_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (thread_id, agent_id)
);

CREATE TABLE shiftwork_work.chat_messages (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL,
    thread_id UUID NOT NULL REFERENCES shiftwork_work.chat_threads (id) ON DELETE CASCADE,
    seq BIGINT NOT NULL,
    sender_kind TEXT NOT NULL CHECK (sender_kind IN ('HUMAN', 'AGENT', 'SYSTEM')),
    sender_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    sender_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    reply_to_message_id UUID REFERENCES shiftwork_work.chat_messages (id) ON DELETE SET NULL,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    hop_depth INTEGER NOT NULL DEFAULT 0 CHECK (hop_depth >= 0 AND hop_depth <= 3),
    body_text TEXT NOT NULL,
    handoff_target_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    linked_task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (thread_id, seq)
);

ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN chat_thread_id UUID REFERENCES shiftwork_work.chat_threads (id) ON DELETE SET NULL,
    ADD COLUMN chat_message_id UUID,
    ADD COLUMN parent_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    ADD COLUMN trace_id UUID,
    ADD COLUMN hop_depth INTEGER NOT NULL DEFAULT 0 CHECK (hop_depth >= 0 AND hop_depth <= 3),
    ADD COLUMN tool_calls_summary JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN log_storage_uri VARCHAR(500);

CREATE INDEX task_runs_by_chat_thread
    ON shiftwork_work.task_runs (chat_thread_id, created_at);

CREATE INDEX task_runs_by_trace
    ON shiftwork_work.task_runs (trace_id, created_at);

ALTER TABLE shiftwork_work.task_runs
    DROP CONSTRAINT IF EXISTS task_runs_trigger_kind_check;

ALTER TABLE shiftwork_work.task_runs
    ADD CONSTRAINT task_runs_trigger_kind_check CHECK (
        trigger_kind IN ('ON_DEMAND', 'SCHEDULED', 'HANDOFF', 'RETRY', 'TEST', 'CHAT')
    );

CREATE TABLE shiftwork_runtime.user_tool_connections (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    owner_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    tool_kind TEXT NOT NULL CHECK (tool_kind IN ('GMAIL_READONLY')),
    account_label VARCHAR(240) NOT NULL CHECK (btrim(account_label) <> ''),
    encrypted_refresh_token BYTEA,
    refresh_iv BYTEA CHECK (refresh_iv IS NULL OR octet_length(refresh_iv) = 12),
    encrypted_access_token BYTEA,
    access_iv BYTEA CHECK (access_iv IS NULL OR octet_length(access_iv) = 12),
    access_expires_at TIMESTAMPTZ,
    status TEXT NOT NULL DEFAULT 'CONNECTED' CHECK (status IN ('CONNECTED', 'NEEDS_REAUTH', 'REVOKED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, owner_user_id, tool_kind, account_label)
);

CREATE INDEX user_tool_connections_by_owner
    ON shiftwork_runtime.user_tool_connections (company_id, owner_user_id, created_at DESC);

CREATE TABLE shiftwork_runtime.tool_oauth_states (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    tool_kind TEXT NOT NULL CHECK (tool_kind IN ('GMAIL_READONLY')),
    return_origin VARCHAR(255),
    state_hash CHAR(64) NOT NULL UNIQUE,
    code_verifier_encrypted BYTEA NOT NULL,
    code_verifier_iv BYTEA NOT NULL CHECK (octet_length(code_verifier_iv) = 12),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX tool_oauth_states_expires
    ON shiftwork_runtime.tool_oauth_states (expires_at)
    WHERE consumed_at IS NULL;

CREATE TABLE shiftwork_runtime.agent_tool_grants (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    tool_connection_id UUID NOT NULL REFERENCES shiftwork_runtime.user_tool_connections (id) ON DELETE CASCADE,
    owner_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    capability_mask BIGINT NOT NULL CHECK (capability_mask >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (agent_id, tool_connection_id)
);

CREATE INDEX agent_tool_grants_by_agent
    ON shiftwork_runtime.agent_tool_grants (company_id, agent_id);
