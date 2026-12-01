-- Phase 3: Configurable Agent Task-Creation & Assignment Allowances,
-- Subtasks (parent_task_id, hierarchy_depth), Typed Dependency DAG (task_relations),
-- Idempotency Keys + Duplicate Guard Indexing, and Auto-Unblock Parent Wakeup Trigger.

-- 1. Extend approvals for CREATE_TASK / CREATE_SUBTASKS proposals and approved_task_id link
ALTER TABLE shiftwork_work.approvals
    DROP CONSTRAINT IF EXISTS approvals_action_kind_check;

ALTER TABLE shiftwork_work.approvals
    ADD CONSTRAINT approvals_action_kind_check CHECK (
        action_kind IN (
            'ACTIVATE_AGENT', 'EXTERNAL_SEND', 'PUBLISH_DOC', 'EXECUTE_PLAN', 'SPEND_OVERRIDE',
            'CREATE_TASK', 'CREATE_SUBTASKS'
        )
    );

ALTER TABLE shiftwork_work.approvals
    ADD COLUMN IF NOT EXISTS approved_task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL;

-- 2. Backfill agents.permissions_json with Phase 3 task creation & assignment defaults cleanly
ALTER TABLE shiftwork_agent.agents
    ALTER COLUMN permissions_json SET DEFAULT '{"canPublishDocs":true,"canEditDocs":true,"canCreateTasks":true,"canAssignTasksWithinCompany":true,"canWebSearch":false,"requireApprovalForExternalSend":true,"requireApprovalForDocPublish":false,"allowedEgressDomains":[],"taskCreationMode":"DIRECT","canAssignToAgents":true,"canAssignToHumans":false,"maxTasksPerRun":5,"maxTasksPerHour":20,"maxAgentHierarchyDepth":2,"allowedAssigneeAgentIds":[],"allowedTaskTypes":[]}'::jsonb;

UPDATE shiftwork_agent.agents
   SET permissions_json = jsonb_build_object(
       'taskCreationMode', CASE WHEN COALESCE((permissions_json->>'canCreateTasks')::boolean, true) THEN 'DIRECT' ELSE 'DISABLED' END,
       'canAssignToAgents', COALESCE((permissions_json->>'canAssignTasksWithinCompany')::boolean, true),
       'canAssignToHumans', false,
       'maxTasksPerRun', 5,
       'maxTasksPerHour', 20,
       'maxAgentHierarchyDepth', 2,
       'allowedAssigneeAgentIds', '[]'::jsonb,
       'allowedTaskTypes', '[]'::jsonb
   ) || permissions_json;

-- 3. Subtasks hierarchy and quota / duplicate-title lookup indexes on tasks
ALTER TABLE shiftwork_work.tasks
    ADD COLUMN IF NOT EXISTS parent_task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS hierarchy_depth INTEGER NOT NULL DEFAULT 0 CHECK (hierarchy_depth >= 0 AND hierarchy_depth <= 10);

ALTER TABLE shiftwork_work.tasks
    ADD CONSTRAINT tasks_no_self_parent CHECK (parent_task_id IS NULL OR parent_task_id <> id);

CREATE INDEX IF NOT EXISTS tasks_by_parent
    ON shiftwork_work.tasks (company_id, parent_task_id)
    WHERE parent_task_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS tasks_by_created_agent_time
    ON shiftwork_work.tasks (company_id, created_by_agent_id, created_at DESC)
    WHERE created_by_agent_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS tasks_by_created_run
    ON shiftwork_work.tasks (company_id, created_by_run_id)
    WHERE created_by_run_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS tasks_open_normalized_title
    ON shiftwork_work.tasks (
        company_id,
        COALESCE(parent_task_id, '00000000-0000-0000-0000-000000000000'::uuid),
        lower(btrim(title))
    )
    WHERE status NOT IN ('DONE', 'CANCELLED');

-- 4. Typed dependency & relationship graph
CREATE TABLE shiftwork_work.task_relations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    source_task_id UUID NOT NULL,
    target_task_id UUID NOT NULL,
    relation_type TEXT NOT NULL CHECK (relation_type IN ('BLOCKS', 'DISCOVERED_FROM', 'RELATES_TO')),
    created_by_type TEXT NOT NULL DEFAULT 'USER' CHECK (created_by_type IN ('USER', 'AGENT', 'SYSTEM')),
    created_by_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    created_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, source_task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    FOREIGN KEY (company_id, target_task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    UNIQUE (company_id, source_task_id, target_task_id, relation_type),
    CHECK (source_task_id <> target_task_id)
);

CREATE INDEX task_relations_by_source
    ON shiftwork_work.task_relations (company_id, source_task_id, relation_type);

CREATE INDEX task_relations_by_target
    ON shiftwork_work.task_relations (company_id, target_task_id, relation_type);

-- 5. Agent task-creation idempotency keys
CREATE TABLE shiftwork_work.task_create_idempotency_keys (
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    actor_agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    idempotency_key VARCHAR(160) NOT NULL,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL,
    approval_id UUID REFERENCES shiftwork_work.approvals (id) ON DELETE SET NULL,
    request_sha256 CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (company_id, actor_agent_id, idempotency_key)
);

-- 6. Extend wakeup reasons & run triggers for ALL_SUBTASKS_COMPLETED parent notifications
ALTER TABLE shiftwork_work.task_runs
    DROP CONSTRAINT IF EXISTS task_runs_trigger_kind_check;

ALTER TABLE shiftwork_work.task_runs
    ADD CONSTRAINT task_runs_trigger_kind_check CHECK (
        trigger_kind IN (
            'ON_DEMAND', 'SCHEDULED', 'HANDOFF', 'RETRY', 'TEST', 'CHAT',
            'COMMENT_WAKE', 'CLARIFICATION_ANSWERED', 'BLOCKERS_RESOLVED', 'ALL_SUBTASKS_COMPLETED'
        )
    );

ALTER TABLE shiftwork_work.task_wakeup_requests
    DROP CONSTRAINT IF EXISTS task_wakeup_requests_wake_reason_check;

ALTER TABLE shiftwork_work.task_wakeup_requests
    ADD CONSTRAINT task_wakeup_requests_wake_reason_check CHECK (
        wake_reason IN (
            'MENTION', 'COMMENT', 'CLARIFICATION_ANSWERED', 'ASSIGNED', 'BLOCKERS_RESOLVED', 'ALL_SUBTASKS_COMPLETED'
        )
    );
