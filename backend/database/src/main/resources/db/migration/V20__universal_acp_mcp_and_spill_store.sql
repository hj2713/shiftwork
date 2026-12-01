-- Phase 2: Universal ACP Runtime, shiftwork-mcp Approval Gates, and Large-Output Spill-Store.

CREATE TABLE shiftwork_work.run_spills (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    stream_kind TEXT NOT NULL DEFAULT 'stdout'
        CHECK (stream_kind IN ('stdout', 'stderr', 'combined', 'tool_output')),
    storage_key VARCHAR(400) NOT NULL UNIQUE,
    byte_size BIGINT NOT NULL CHECK (byte_size >= 0),
    line_count INTEGER NOT NULL CHECK (line_count >= 0),
    sha256 CHAR(64) NOT NULL,
    preview_text VARCHAR(2000) NOT NULL DEFAULT '',
    step_id VARCHAR(120),
    tool_name VARCHAR(120),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ
);

CREATE INDEX run_spills_by_company_run
    ON shiftwork_work.run_spills (company_id, run_id, created_at);

ALTER TABLE shiftwork_agent.agents
    ADD COLUMN engine_id VARCHAR(64);

ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN acp_engine_id VARCHAR(64),
    ADD COLUMN acp_session_id VARCHAR(200),
    ADD COLUMN runtime_phase VARCHAR(64),
    ADD COLUMN pending_approval_id UUID REFERENCES shiftwork_work.approvals (id) ON DELETE SET NULL,
    ADD COLUMN acp_approval_in_place BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE shiftwork_work.approvals
    DROP CONSTRAINT IF EXISTS approvals_action_kind_check;

ALTER TABLE shiftwork_work.approvals
    ADD CONSTRAINT approvals_action_kind_check CHECK (
        action_kind IN (
            'ACTIVATE_AGENT', 'EXTERNAL_SEND', 'PUBLISH_DOC', 'EXECUTE_PLAN',
            'SPEND_OVERRIDE', 'CREATE_TASK', 'CREATE_SUBTASKS', 'TOOL_PERMISSION'
        )
    );

ALTER TABLE shiftwork_work.approvals
    ADD COLUMN acp_permission_request_id VARCHAR(120),
    ADD COLUMN acp_selected_option_id VARCHAR(120);
