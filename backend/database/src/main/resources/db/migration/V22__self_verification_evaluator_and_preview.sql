-- Phase 3: Headless Self-Verification (verify_web_preview), Frozen Sprint Contracts,
-- Fresh-Context Independent Evaluator Rounds, and Sandboxed Live Preview support.

CREATE TABLE shiftwork_work.run_sprint_contracts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL REFERENCES shiftwork_work.tasks (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    contract_version INTEGER NOT NULL DEFAULT 1,
    contract_hash CHAR(64) NOT NULL,
    criteria_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    frozen_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (run_id)
);

CREATE INDEX run_sprint_contracts_by_company_task
    ON shiftwork_work.run_sprint_contracts (company_id, task_id, frozen_at DESC);

CREATE TABLE shiftwork_work.run_verifications (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    tool_name VARCHAR(64) NOT NULL DEFAULT 'verify_web_preview',
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'PASSED', 'FAILED')),
    entry_path VARCHAR(500) NOT NULL DEFAULT 'index.html',
    routes_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    checks_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    console_error_count INTEGER NOT NULL DEFAULT 0 CHECK (console_error_count >= 0),
    page_error_count INTEGER NOT NULL DEFAULT 0 CHECK (page_error_count >= 0),
    failed_asset_count INTEGER NOT NULL DEFAULT 0 CHECK (failed_asset_count >= 0),
    broken_image_count INTEGER NOT NULL DEFAULT 0 CHECK (broken_image_count >= 0),
    overflow_count INTEGER NOT NULL DEFAULT 0 CHECK (overflow_count >= 0),
    summary TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ
);

CREATE INDEX run_verifications_by_company_run
    ON shiftwork_work.run_verifications (company_id, run_id, created_at DESC);

CREATE TABLE shiftwork_work.run_verification_artifacts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    verification_id UUID NOT NULL REFERENCES shiftwork_work.run_verifications (id) ON DELETE CASCADE,
    route VARCHAR(500) NOT NULL DEFAULT '/',
    viewport VARCHAR(32) NOT NULL DEFAULT 'desktop',
    content_type VARCHAR(120) NOT NULL DEFAULT 'image/png',
    storage_key VARCHAR(400) NOT NULL UNIQUE,
    byte_size BIGINT NOT NULL CHECK (byte_size >= 0),
    sha256 CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX run_verification_artifacts_by_run
    ON shiftwork_work.run_verification_artifacts (company_id, run_id, verification_id, created_at);

CREATE TABLE shiftwork_work.run_evaluations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    contract_id UUID REFERENCES shiftwork_work.run_sprint_contracts (id) ON DELETE SET NULL,
    round_number INTEGER NOT NULL CHECK (round_number >= 1),
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'PASSED', 'FAILED')),
    evaluator_session_id VARCHAR(200),
    evaluator_engine_id VARCHAR(64),
    criteria_results_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    findings_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    summary TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    UNIQUE (run_id, round_number)
);

CREATE INDEX run_evaluations_by_company_run
    ON shiftwork_work.run_evaluations (company_id, run_id, round_number DESC);

ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN verification_status TEXT NOT NULL DEFAULT 'NONE'
        CHECK (verification_status IN ('NONE', 'PENDING', 'RUNNING', 'PASSED', 'FAILED')),
    ADD COLUMN evaluation_status TEXT NOT NULL DEFAULT 'NONE'
        CHECK (evaluation_status IN ('NONE', 'PENDING', 'RUNNING', 'PASSED', 'FAILED')),
    ADD COLUMN evaluation_rounds INTEGER NOT NULL DEFAULT 0 CHECK (evaluation_rounds >= 0);
