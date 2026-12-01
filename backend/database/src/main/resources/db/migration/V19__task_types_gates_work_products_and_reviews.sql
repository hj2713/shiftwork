-- Phase 4 Tasks: Task Types & Custom Field Schemas, Two-Stage Mandatory Gates,
-- Task Work Products & External Objects (Git commits/branches/previews/PRs),
-- and Contract-Bound Multi-Reviewer Sign-Off Decisions.

-- 1. Company-scoped Task Types & Declarative JSONB Field Schemas
CREATE TABLE shiftwork_work.task_types (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    key VARCHAR(64) NOT NULL CHECK (btrim(key) <> ''),
    name VARCHAR(120) NOT NULL CHECK (btrim(name) <> ''),
    description VARCHAR(500),
    icon VARCHAR(64),
    field_schema_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    core_field_rules_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    review_policy TEXT NOT NULL DEFAULT 'NONE'
        CHECK (review_policy IN ('NONE', 'ANY_REVIEWER', 'ALL_REVIEWERS', 'HUMAN_REQUIRED')),
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    archived_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, id),
    UNIQUE (company_id, key)
);

CREATE UNIQUE INDEX task_types_one_active_default
    ON shiftwork_work.task_types (company_id)
    WHERE is_default AND archived_at IS NULL;

CREATE INDEX task_types_by_company
    ON shiftwork_work.task_types (company_id, is_default DESC, key ASC);

-- Seed built-in task types for existing companies
INSERT INTO shiftwork_work.task_types (
    company_id, key, name, description, icon, field_schema_json, core_field_rules_json, review_policy, is_default
)
SELECT c.id,
       v.type_key,
       v.type_name,
       v.type_desc,
       v.type_icon,
       v.field_schema::jsonb,
       v.core_rules::jsonb,
       v.review_policy,
       v.is_default
  FROM shiftwork_company.companies c
  CROSS JOIN (
      VALUES
          ('GENERAL', 'General', 'Flexible default task for fast backlog capture and day-to-day execution.', 'layers',
           '[]', '{}', 'NONE', TRUE),
          ('CODE_CHANGE', 'Code Change', 'Engineering implementation work tracked with branches, commits, and diffs.', 'git-branch',
           '[{"key":"target_repo_area","label":"Target repo area","type":"TEXT","options":[],"defaultValue":null,"requiredAt":"READY","contractRelevant":true},{"key":"branch_strategy","label":"Branch strategy","type":"SELECT","options":["WORKTREE_BRANCH","PR_REQUIRED"],"defaultValue":"WORKTREE_BRANCH","requiredAt":"NEVER","contractRelevant":false}]',
           '{}', 'NONE', FALSE),
          ('RESEARCH', 'Research', 'Discovery or analysis deliverable with structured output expectations.', 'search',
           '[{"key":"expected_output_format","label":"Expected output format","type":"SELECT","options":["MARKDOWN_MEMO","COMPARISON_TABLE","EXECUTIVE_SUMMARY","RAW_NOTES"],"defaultValue":"MARKDOWN_MEMO","requiredAt":"READY","contractRelevant":true},{"key":"sources_scope","label":"Sources scope","type":"TEXT","options":[],"defaultValue":null,"requiredAt":"NEVER","contractRelevant":false}]',
           '{}', 'NONE', FALSE),
          ('BUG', 'Bug', 'Defect investigation and fix requiring reproduction context before dispatch.', 'bug',
           '[{"key":"repro_steps","label":"Repro steps","type":"MARKDOWN","options":[],"defaultValue":null,"requiredAt":"READY","contractRelevant":true},{"key":"severity","label":"Severity","type":"SELECT","options":["LOW","MEDIUM","HIGH","CRITICAL"],"defaultValue":"MEDIUM","requiredAt":"READY","contractRelevant":false}]',
           '{}', 'NONE', FALSE),
          ('REVIEW', 'Review', 'Focused verification or sign-off task requiring explicit reviewer approval.', 'check-circle',
           '[{"key":"review_scope","label":"Review scope","type":"MARKDOWN","options":[],"defaultValue":null,"requiredAt":"READY","contractRelevant":true}]',
           '{}', 'ANY_REVIEWER', FALSE)
  ) AS v(type_key, type_name, type_desc, type_icon, field_schema, core_rules, review_policy, is_default)
ON CONFLICT (company_id, key) DO NOTHING;

-- 2. Extend tasks & contract revisions with task type, custom fields JSONB, and review policy
ALTER TABLE shiftwork_work.tasks
    ADD COLUMN task_type_id UUID,
    ADD COLUMN task_type_key VARCHAR(64) NOT NULL DEFAULT 'GENERAL',
    ADD COLUMN custom_fields_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN review_policy TEXT NOT NULL DEFAULT 'NONE'
        CHECK (review_policy IN ('NONE', 'ANY_REVIEWER', 'ALL_REVIEWERS', 'HUMAN_REQUIRED')),
    ADD CONSTRAINT tasks_task_type_fk
        FOREIGN KEY (company_id, task_type_id) REFERENCES shiftwork_work.task_types (company_id, id);

UPDATE shiftwork_work.tasks t
   SET task_type_id = tt.id,
       task_type_key = tt.key
  FROM shiftwork_work.task_types tt
 WHERE tt.company_id = t.company_id
   AND tt.key = 'GENERAL'
   AND t.task_type_id IS NULL;

CREATE INDEX tasks_by_company_type
    ON shiftwork_work.tasks (company_id, task_type_key, status);

ALTER TABLE shiftwork_work.task_contract_revisions
    ADD COLUMN custom_fields_json JSONB NOT NULL DEFAULT '{}'::jsonb;

-- 3. External objects sync cache (GitHub PRs/issues/commits when EXT-01 is enabled)
CREATE TABLE shiftwork_work.external_objects (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    provider VARCHAR(40) NOT NULL CHECK (provider IN ('GITHUB', 'GITLAB', 'LINEAR', 'SHIFTWORK', 'CUSTOM')),
    object_type VARCHAR(40) NOT NULL CHECK (object_type IN ('PULL_REQUEST', 'ISSUE', 'COMMIT', 'BRANCH', 'PREVIEW', 'OTHER')),
    external_id VARCHAR(255) NOT NULL CHECK (btrim(external_id) <> ''),
    url VARCHAR(1000),
    title VARCHAR(300),
    state VARCHAR(64),
    review_state VARCHAR(64),
    raw_summary_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    synced_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, id),
    UNIQUE (company_id, provider, object_type, external_id)
);

CREATE INDEX external_objects_by_company
    ON shiftwork_work.external_objects (company_id, provider, object_type, synced_at DESC);

-- 4. Unified Task Work Products (Git branches, commits, diffs, previews, docs, artifacts, PRs)
CREATE TABLE shiftwork_work.task_work_products (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    external_object_id UUID REFERENCES shiftwork_work.external_objects (id) ON DELETE SET NULL,
    product_type TEXT NOT NULL CHECK (product_type IN (
        'BRANCH', 'COMMIT', 'PULL_REQUEST', 'PREVIEW_URL', 'DOCUMENT', 'ARTIFACT', 'RUNTIME_SERVICE'
    )),
    provider TEXT NOT NULL CHECK (provider IN (
        'SHIFTWORK_GIT', 'GITHUB', 'LOCAL_PREVIEW', 'SHIFTWORK_DOC', 'CUSTOM'
    )),
    external_id VARCHAR(255),
    title VARCHAR(300) NOT NULL CHECK (btrim(title) <> ''),
    url VARCHAR(1000),
    branch_name VARCHAR(200),
    commit_sha VARCHAR(64),
    base_commit_sha VARCHAR(64),
    diff_stat_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN (
        'ACTIVE', 'READY_FOR_REVIEW', 'APPROVED', 'CHANGES_REQUESTED', 'MERGED', 'CLOSED', 'DRAFT'
    )),
    is_primary BOOLEAN NOT NULL DEFAULT FALSE,
    metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_by_type TEXT NOT NULL DEFAULT 'SYSTEM' CHECK (created_by_type IN ('USER', 'AGENT', 'RUNNER', 'SYSTEM')),
    created_by_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    created_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX task_work_products_unique_external
    ON shiftwork_work.task_work_products (company_id, task_id, product_type, provider, external_id)
    WHERE external_id IS NOT NULL;

CREATE UNIQUE INDEX task_work_products_one_primary
    ON shiftwork_work.task_work_products (company_id, task_id)
    WHERE is_primary;

CREATE INDEX task_work_products_by_task
    ON shiftwork_work.task_work_products (company_id, task_id, is_primary DESC, updated_at DESC);

CREATE INDEX task_work_products_by_run
    ON shiftwork_work.task_work_products (company_id, run_id)
    WHERE run_id IS NOT NULL;

-- 5. Contract-bound Multi-Reviewer Sign-Off Decisions
CREATE TABLE shiftwork_work.task_review_decisions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    work_product_id UUID REFERENCES shiftwork_work.task_work_products (id) ON DELETE SET NULL,
    contract_version INTEGER NOT NULL CHECK (contract_version >= 1),
    reviewer_type TEXT NOT NULL CHECK (reviewer_type IN ('USER', 'AGENT')),
    reviewer_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    reviewer_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    reviewer_label VARCHAR(160) NOT NULL,
    outcome TEXT NOT NULL CHECK (outcome IN ('APPROVED', 'CHANGES_REQUESTED')),
    note TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    CONSTRAINT task_review_decisions_actor_check CHECK (
        (reviewer_type = 'USER' AND reviewer_user_id IS NOT NULL AND reviewer_agent_id IS NULL)
        OR (reviewer_type = 'AGENT' AND reviewer_agent_id IS NOT NULL AND reviewer_user_id IS NULL)
    )
);

CREATE INDEX task_review_decisions_by_task
    ON shiftwork_work.task_review_decisions (company_id, task_id, created_at DESC);

CREATE INDEX task_review_decisions_by_contract
    ON shiftwork_work.task_review_decisions (company_id, task_id, contract_version DESC, reviewer_type, created_at DESC);

-- 6. Extend wakeup reasons & run triggers for CHANGES_REQUESTED review feedback
ALTER TABLE shiftwork_work.task_runs
    DROP CONSTRAINT IF EXISTS task_runs_trigger_kind_check;

ALTER TABLE shiftwork_work.task_runs
    ADD CONSTRAINT task_runs_trigger_kind_check CHECK (
        trigger_kind IN (
            'ON_DEMAND', 'SCHEDULED', 'HANDOFF', 'RETRY', 'TEST', 'CHAT',
            'COMMENT_WAKE', 'CLARIFICATION_ANSWERED', 'BLOCKERS_RESOLVED',
            'ALL_SUBTASKS_COMPLETED', 'CHANGES_REQUESTED'
        )
    );

ALTER TABLE shiftwork_work.task_wakeup_requests
    DROP CONSTRAINT IF EXISTS task_wakeup_requests_wake_reason_check;

ALTER TABLE shiftwork_work.task_wakeup_requests
    ADD CONSTRAINT task_wakeup_requests_wake_reason_check CHECK (
        wake_reason IN (
            'MENTION', 'COMMENT', 'CLARIFICATION_ANSWERED', 'ASSIGNED',
            'BLOCKERS_RESOLVED', 'ALL_SUBTASKS_COMPLETED', 'CHANGES_REQUESTED'
        )
    );
