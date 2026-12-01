-- Phase 1: Managed Company Git Workspaces, Per-Run Worktrees, Bounded Concurrency, and OAuth Token Generation Locks.

CREATE TABLE shiftwork_company.company_workspaces (
    company_id UUID PRIMARY KEY REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    workspace_mode TEXT NOT NULL DEFAULT 'SHIFTWORK_MANAGED'
        CHECK (workspace_mode IN ('SHIFTWORK_MANAGED', 'EXTERNAL_GITHUB')),
    storage_key VARCHAR(255) NOT NULL UNIQUE,
    default_branch VARCHAR(120) NOT NULL DEFAULT 'main',
    head_commit_sha VARCHAR(64),
    readiness TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (readiness IN ('PENDING', 'READY', 'ERROR')),
    max_concurrent_runs INTEGER NOT NULL DEFAULT 3
        CHECK (max_concurrent_runs >= 1 AND max_concurrent_runs <= 16),
    external_remote_url VARCHAR(500),
    external_repo_full_name VARCHAR(255),
    last_error VARCHAR(500),
    initialized_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Backfill lazy workspace records for any companies created before V14.
INSERT INTO shiftwork_company.company_workspaces (company_id, storage_key)
SELECT id, 'workspaces/' || id::text || '/repo'
  FROM shiftwork_company.companies
ON CONFLICT (company_id) DO NOTHING;

ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN workspace_state TEXT
        CHECK (workspace_state IS NULL OR workspace_state IN (
            'PENDING', 'WAITING_SLOT', 'PROVISIONING', 'READY',
            'COMPLETED_UNMERGED', 'MERGED', 'PRUNED', 'FAILED'
        )),
    ADD COLUMN base_branch VARCHAR(120),
    ADD COLUMN base_commit_sha VARCHAR(64),
    ADD COLUMN run_branch VARCHAR(200),
    ADD COLUMN worktree_key VARCHAR(300),
    ADD COLUMN workspace_head_sha VARCHAR(64),
    ADD COLUMN workspace_slot_acquired_at TIMESTAMPTZ,
    ADD COLUMN workspace_cleaned_at TIMESTAMPTZ;

CREATE INDEX task_runs_by_company_workspace_active
    ON shiftwork_work.task_runs (company_id, status)
    WHERE status = 'RUNNING';

CREATE INDEX task_runs_by_workspace_prunable
    ON shiftwork_work.task_runs (company_id, workspace_state, finished_at)
    WHERE worktree_key IS NOT NULL;

ALTER TABLE shiftwork_runtime.ai_connections
    ADD COLUMN oauth_token_generation BIGINT NOT NULL DEFAULT 1
        CHECK (oauth_token_generation >= 1);

ALTER TABLE shiftwork_runtime.user_tool_connections
    ADD COLUMN token_generation BIGINT NOT NULL DEFAULT 1
        CHECK (token_generation >= 1);
