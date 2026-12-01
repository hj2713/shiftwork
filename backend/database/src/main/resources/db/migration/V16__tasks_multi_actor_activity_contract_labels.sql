-- Phase 1 Tasks: Multi-actor authorship & ownership, participants & read states,
-- transactional field-diff activity log, frozen acceptance contracts, labels,
-- optimistic concurrency version, and trigram/full-text search indexes.

CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- 1. Extend tasks with multi-actor attribution, mutual-exclusion assignee,
--    lifecycle timestamps, acceptance contract, optimistic version, and activity seq.
ALTER TABLE shiftwork_work.tasks
    ADD COLUMN created_by_type TEXT NOT NULL DEFAULT 'USER'
        CHECK (created_by_type IN ('USER', 'AGENT', 'SYSTEM')),
    ADD COLUMN created_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    ADD COLUMN created_by_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    ADD COLUMN responsible_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    ADD COLUMN assignee_type TEXT NOT NULL DEFAULT 'NONE'
        CHECK (assignee_type IN ('NONE', 'USER', 'AGENT')),
    ADD COLUMN assignee_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    ADD COLUMN started_at TIMESTAMPTZ,
    ADD COLUMN completed_at TIMESTAMPTZ,
    ADD COLUMN cancelled_at TIMESTAMPTZ,
    ADD COLUMN next_activity_seq BIGINT NOT NULL DEFAULT 1 CHECK (next_activity_seq >= 1),
    ADD COLUMN acceptance_criteria TEXT,
    ADD COLUMN contract_version INTEGER NOT NULL DEFAULT 1 CHECK (contract_version >= 1),
    ADD COLUMN contract_hash CHAR(64),
    ADD COLUMN contract_updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1);

UPDATE shiftwork_work.tasks t
   SET assignee_type = CASE WHEN t.assigned_agent_id IS NOT NULL THEN 'AGENT' ELSE 'NONE' END,
       responsible_user_id = COALESCE(
           t.created_by_user_id,
           (SELECT m.user_id FROM shiftwork_company.company_memberships m
             WHERE m.company_id = t.company_id AND m.role = 'OWNER'
             ORDER BY m.user_id LIMIT 1)
       ),
       started_at = CASE
           WHEN t.status IN ('IN_PROGRESS', 'IN_REVIEW', 'DONE') THEN COALESCE(t.updated_at, t.created_at)
           ELSE NULL
       END,
       completed_at = CASE WHEN t.status = 'DONE' THEN COALESCE(t.updated_at, t.created_at) ELSE NULL END,
       cancelled_at = CASE WHEN t.status = 'CANCELLED' THEN COALESCE(t.updated_at, t.created_at) ELSE NULL END,
       contract_updated_at = COALESCE(t.updated_at, t.created_at),
       contract_hash = encode(sha256(convert_to(
           octet_length(btrim(t.title))::text || ':' || btrim(t.title) || '|' ||
           CASE WHEN t.description IS NULL THEN '-1' ELSE octet_length(t.description)::text || ':' || t.description END || '|' ||
           '-1' || '|' ||
           octet_length(COALESCE((
               SELECT string_agg(td.document_id::text, ',' ORDER BY td.position)
               FROM shiftwork_work.task_documents td
               WHERE td.company_id = t.company_id AND td.task_id = t.id
           ), ''))::text || ':' || COALESCE((
               SELECT string_agg(td.document_id::text, ',' ORDER BY td.position)
               FROM shiftwork_work.task_documents td
               WHERE td.company_id = t.company_id AND td.task_id = t.id
           ), ''),
           'UTF8'
       )), 'hex');

ALTER TABLE shiftwork_work.tasks
    ALTER COLUMN contract_hash SET NOT NULL;

ALTER TABLE shiftwork_work.tasks
    ADD CONSTRAINT tasks_assignee_mutual_exclusion CHECK (
        (assignee_type = 'NONE' AND assignee_user_id IS NULL AND assigned_agent_id IS NULL)
        OR (assignee_type = 'USER' AND assignee_user_id IS NOT NULL AND assigned_agent_id IS NULL)
        OR (assignee_type = 'AGENT' AND assigned_agent_id IS NOT NULL AND assignee_user_id IS NULL)
    ),
    ADD CONSTRAINT tasks_created_by_actor_consistency CHECK (
        (created_by_type = 'USER' AND created_by_agent_id IS NULL)
        OR (created_by_type = 'AGENT' AND created_by_agent_id IS NOT NULL)
        OR (created_by_type = 'SYSTEM')
    );

CREATE INDEX tasks_by_assignee_user
    ON shiftwork_work.tasks (company_id, assignee_user_id, status)
    WHERE assignee_user_id IS NOT NULL;

CREATE INDEX tasks_by_created_by_type
    ON shiftwork_work.tasks (company_id, created_by_type, updated_at DESC);

CREATE INDEX tasks_search_trgm
    ON shiftwork_work.tasks USING gin (
        (task_key || ' ' || title || ' ' || COALESCE(description, '')) gin_trgm_ops
    );

-- 2. Task participants (Collaborators, Reviewers, Watchers)
CREATE TABLE shiftwork_work.task_participants (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    participant_type TEXT NOT NULL CHECK (participant_type IN ('USER', 'AGENT')),
    user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    role TEXT NOT NULL CHECK (role IN ('COLLABORATOR', 'REVIEWER', 'WATCHER')),
    added_by_type TEXT NOT NULL DEFAULT 'USER' CHECK (added_by_type IN ('USER', 'AGENT', 'SYSTEM')),
    added_by_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    added_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    CONSTRAINT task_participants_actor_check CHECK (
        (participant_type = 'USER' AND user_id IS NOT NULL AND agent_id IS NULL)
        OR (participant_type = 'AGENT' AND agent_id IS NOT NULL AND user_id IS NULL)
    )
);

CREATE UNIQUE INDEX task_participants_unique_user
    ON shiftwork_work.task_participants (task_id, user_id, role)
    WHERE participant_type = 'USER';

CREATE UNIQUE INDEX task_participants_unique_agent
    ON shiftwork_work.task_participants (task_id, agent_id, role)
    WHERE participant_type = 'AGENT';

CREATE INDEX task_participants_by_user
    ON shiftwork_work.task_participants (company_id, user_id)
    WHERE participant_type = 'USER';

CREATE INDEX task_participants_by_agent
    ON shiftwork_work.task_participants (company_id, agent_id)
    WHERE participant_type = 'AGENT';

-- 3. Per-user read states
CREATE TABLE shiftwork_work.task_read_states (
    company_id UUID NOT NULL,
    task_id UUID NOT NULL,
    user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    last_read_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    archived_from_inbox_at TIMESTAMPTZ,
    PRIMARY KEY (company_id, task_id, user_id),
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE
);

CREATE INDEX task_read_states_by_user
    ON shiftwork_work.task_read_states (company_id, user_id, last_read_at);

INSERT INTO shiftwork_work.task_read_states (company_id, task_id, user_id, last_read_at)
SELECT t.company_id, t.id, COALESCE(t.created_by_user_id, m.user_id), t.updated_at
  FROM shiftwork_work.tasks t
  LEFT JOIN LATERAL (
      SELECT cm.user_id FROM shiftwork_company.company_memberships cm
       WHERE cm.company_id = t.company_id AND cm.role = 'OWNER'
       ORDER BY cm.user_id LIMIT 1
  ) m ON TRUE
 WHERE COALESCE(t.created_by_user_id, m.user_id) IS NOT NULL
ON CONFLICT (company_id, task_id, user_id) DO NOTHING;

-- 4. Structured Jira-style task activity log
CREATE TABLE shiftwork_work.task_activity (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    seq BIGINT NOT NULL CHECK (seq >= 1),
    actor_type TEXT NOT NULL CHECK (actor_type IN ('USER', 'AGENT', 'RUNNER', 'SYSTEM')),
    actor_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    actor_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    actor_label VARCHAR(160) NOT NULL,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    action_code VARCHAR(80) NOT NULL,
    category TEXT NOT NULL DEFAULT 'CHANGES' CHECK (category IN ('CHANGES', 'RUNS')),
    changes_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    summary VARCHAR(500) NOT NULL,
    metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    UNIQUE (task_id, seq)
);

CREATE INDEX task_activity_by_task_seq
    ON shiftwork_work.task_activity (company_id, task_id, seq DESC);

CREATE INDEX task_activity_by_task_category
    ON shiftwork_work.task_activity (company_id, task_id, category, seq DESC);

-- Backfill initial task.created activity rows for pre-Phase 1 tasks
INSERT INTO shiftwork_work.task_activity (
    company_id, task_id, seq, actor_type, actor_user_id, actor_agent_id, actor_label,
    action_code, category, changes_json, summary, created_at
)
SELECT t.company_id,
       t.id,
       1,
       'USER',
       t.created_by_user_id,
       NULL,
       COALESCE(u.display_name, u.email, 'Owner'),
       'task.created',
       'CHANGES',
       jsonb_build_array(
           jsonb_build_object('field', 'title', 'from', NULL, 'to', t.title, 'fromLabel', NULL, 'toLabel', t.title),
           jsonb_build_object('field', 'status', 'from', NULL, 'to', t.status, 'fromLabel', NULL, 'toLabel', t.status),
           jsonb_build_object('field', 'priority', 'from', NULL, 'to', t.priority, 'fromLabel', NULL, 'toLabel', t.priority)
       ),
       'Created task ' || t.task_key,
       t.created_at
  FROM shiftwork_work.tasks t
  LEFT JOIN shiftwork_auth.users u ON u.id = t.created_by_user_id;

UPDATE shiftwork_work.tasks
   SET next_activity_seq = 2
 WHERE EXISTS (
     SELECT 1 FROM shiftwork_work.task_activity ta WHERE ta.task_id = tasks.id
 );

-- 5. Frozen Acceptance Contract revisions & run/approval contract version pinning
CREATE TABLE shiftwork_work.task_contract_revisions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    version INTEGER NOT NULL CHECK (version >= 1),
    contract_hash CHAR(64) NOT NULL,
    title VARCHAR(240) NOT NULL,
    description TEXT,
    acceptance_criteria TEXT,
    linked_doc_ids UUID[] NOT NULL DEFAULT '{}'::uuid[],
    author_type TEXT NOT NULL DEFAULT 'USER' CHECK (author_type IN ('USER', 'AGENT', 'SYSTEM')),
    author_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    author_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    author_label VARCHAR(160) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    UNIQUE (task_id, version)
);

CREATE INDEX task_contract_revisions_by_task
    ON shiftwork_work.task_contract_revisions (company_id, task_id, version DESC);

INSERT INTO shiftwork_work.task_contract_revisions (
    company_id, task_id, version, contract_hash, title, description, acceptance_criteria,
    linked_doc_ids, author_type, author_user_id, author_agent_id, author_label, created_at
)
SELECT t.company_id,
       t.id,
       t.contract_version,
       t.contract_hash,
       t.title,
       t.description,
       t.acceptance_criteria,
       ARRAY(
           SELECT td.document_id
           FROM shiftwork_work.task_documents td
           WHERE td.company_id = t.company_id AND td.task_id = t.id
           ORDER BY td.position
       ),
       t.created_by_type,
       t.created_by_user_id,
       t.created_by_agent_id,
       COALESCE(u.display_name, u.email, 'Owner'),
       t.created_at
  FROM shiftwork_work.tasks t
  LEFT JOIN shiftwork_auth.users u ON u.id = t.created_by_user_id;

ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN task_contract_version INTEGER;

UPDATE shiftwork_work.task_runs
   SET task_contract_version = 1
 WHERE task_id IS NOT NULL;

ALTER TABLE shiftwork_work.approvals
    ADD COLUMN task_contract_version INTEGER;

UPDATE shiftwork_work.approvals
   SET task_contract_version = 1
 WHERE task_id IS NOT NULL;

-- 6. Company-scoped labels & task-label links
CREATE TABLE shiftwork_work.task_labels (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    name VARCHAR(60) NOT NULL CHECK (btrim(name) <> ''),
    slug VARCHAR(64) NOT NULL CHECK (btrim(slug) <> ''),
    color VARCHAR(32) NOT NULL DEFAULT '#6366f1',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, slug),
    UNIQUE (company_id, id)
);

CREATE UNIQUE INDEX task_labels_company_name_lower
    ON shiftwork_work.task_labels (company_id, lower(btrim(name)));

CREATE TABLE shiftwork_work.task_label_links (
    company_id UUID NOT NULL,
    task_id UUID NOT NULL,
    label_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (company_id, task_id, label_id),
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    FOREIGN KEY (company_id, label_id) REFERENCES shiftwork_work.task_labels (company_id, id) ON DELETE CASCADE
);

CREATE INDEX task_label_links_by_label
    ON shiftwork_work.task_label_links (company_id, label_id, task_id);
