-- Phase 2 Tasks: Unified Blackboard (TASK_THREAD), Structured Clarifications & BLOCKED Descriptor,
-- 3-Mode Delivery, 4-Layer Anti-Loop Wakeup Queue, and Waiting-On Radar.

-- 1. One TASK_THREAD per task + idempotent client_request_id on chat_messages
CREATE UNIQUE INDEX chat_threads_unique_task_thread
    ON shiftwork_work.chat_threads (company_id, task_id)
    WHERE thread_kind = 'TASK_THREAD' AND task_id IS NOT NULL;

ALTER TABLE shiftwork_work.chat_messages
    ADD COLUMN client_request_id VARCHAR(120);

CREATE UNIQUE INDEX chat_messages_unique_client_request
    ON shiftwork_work.chat_messages (thread_id, client_request_id)
    WHERE client_request_id IS NOT NULL;

-- 2. Extend task_runs trigger_kind for Phase 2 wakeups
ALTER TABLE shiftwork_work.task_runs
    DROP CONSTRAINT IF EXISTS task_runs_trigger_kind_check;

ALTER TABLE shiftwork_work.task_runs
    ADD CONSTRAINT task_runs_trigger_kind_check CHECK (
        trigger_kind IN (
            'ON_DEMAND', 'SCHEDULED', 'HANDOFF', 'RETRY', 'TEST', 'CHAT',
            'COMMENT_WAKE', 'CLARIFICATION_ANSWERED', 'BLOCKERS_RESOLVED'
        )
    );

-- 3. Typed BLOCKED descriptor on tasks
ALTER TABLE shiftwork_work.tasks
    ADD COLUMN waiting_on_type TEXT
        CHECK (waiting_on_type IS NULL OR waiting_on_type IN ('USER', 'AGENT', 'EXTERNAL')),
    ADD COLUMN waiting_on_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    ADD COLUMN waiting_on_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    ADD COLUMN blocked_reason TEXT
        CHECK (blocked_reason IS NULL OR blocked_reason IN (
            'NEEDS_CLARIFICATION', 'WAITING_ON_DEPENDENCY', 'WAITING_ON_APPROVAL', 'EXTERNAL'
        )),
    ADD COLUMN unblock_descriptor JSONB,
    ADD COLUMN blocked_transition_at TIMESTAMPTZ,
    ADD COLUMN blocked_owner_notified_at TIMESTAMPTZ;

ALTER TABLE shiftwork_work.tasks
    ADD CONSTRAINT tasks_blocked_descriptor_only_when_blocked CHECK (
        status = 'BLOCKED' OR (
            waiting_on_type IS NULL
            AND waiting_on_user_id IS NULL
            AND waiting_on_agent_id IS NULL
            AND blocked_reason IS NULL
            AND unblock_descriptor IS NULL
            AND blocked_transition_at IS NULL
            AND blocked_owner_notified_at IS NULL
        )
    ),
    ADD CONSTRAINT tasks_waiting_on_actor_consistency CHECK (
        (waiting_on_type IS NULL AND waiting_on_user_id IS NULL AND waiting_on_agent_id IS NULL)
        OR (waiting_on_type = 'USER' AND waiting_on_user_id IS NOT NULL AND waiting_on_agent_id IS NULL)
        OR (waiting_on_type = 'AGENT' AND waiting_on_agent_id IS NOT NULL AND waiting_on_user_id IS NULL)
        OR (waiting_on_type = 'EXTERNAL' AND waiting_on_user_id IS NULL AND waiting_on_agent_id IS NULL)
    );

CREATE INDEX tasks_waiting_on_radar
    ON shiftwork_work.tasks (company_id, status, waiting_on_type, waiting_on_user_id, waiting_on_agent_id)
    WHERE status = 'BLOCKED';

-- 4. Structured clarification requests and 3-mode deliveries
CREATE TABLE shiftwork_work.task_clarifications (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    chat_message_id UUID REFERENCES shiftwork_work.chat_messages (id) ON DELETE SET NULL,
    requested_by_type TEXT NOT NULL CHECK (requested_by_type IN ('USER', 'AGENT', 'SYSTEM')),
    requested_by_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    requested_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    requested_by_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    requested_by_label VARCHAR(160) NOT NULL,
    addressee_type TEXT NOT NULL CHECK (addressee_type IN ('USER', 'AGENT', 'ANY_HUMAN')),
    addressee_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    addressee_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    resolver_policy TEXT NOT NULL DEFAULT 'NOT_CREATOR'
        CHECK (resolver_policy IN ('HUMAN_ONLY', 'NOT_CREATOR', 'ANYONE')),
    question_payload JSONB NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ANSWERED', 'CANCELLED', 'EXPIRED')),
    answer_payload JSONB,
    resolved_by_type TEXT CHECK (resolved_by_type IS NULL OR resolved_by_type IN ('USER', 'AGENT', 'SYSTEM')),
    resolved_by_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    resolved_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    resolved_by_label VARCHAR(160),
    resolved_at TIMESTAMPTZ,
    escalated_at TIMESTAMPTZ,
    escalated_from_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    escalation_reason VARCHAR(300),
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    CONSTRAINT task_clarifications_requester_check CHECK (
        (requested_by_type = 'USER' AND requested_by_user_id IS NOT NULL AND requested_by_agent_id IS NULL)
        OR (requested_by_type = 'AGENT' AND requested_by_agent_id IS NOT NULL)
        OR (requested_by_type = 'SYSTEM')
    ),
    CONSTRAINT task_clarifications_addressee_check CHECK (
        (addressee_type = 'USER' AND addressee_user_id IS NOT NULL AND addressee_agent_id IS NULL)
        OR (addressee_type = 'AGENT' AND addressee_agent_id IS NOT NULL AND addressee_user_id IS NULL)
        OR (addressee_type = 'ANY_HUMAN' AND addressee_agent_id IS NULL)
    )
);

CREATE INDEX task_clarifications_by_task_status
    ON shiftwork_work.task_clarifications (company_id, task_id, status, created_at DESC);

CREATE INDEX task_clarifications_pending_addressee
    ON shiftwork_work.task_clarifications (company_id, status, addressee_type, addressee_user_id, addressee_agent_id)
    WHERE status = 'PENDING';

CREATE TABLE shiftwork_work.task_clarification_deliveries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    clarification_id UUID NOT NULL REFERENCES shiftwork_work.task_clarifications (id) ON DELETE CASCADE,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    delivery_mode TEXT NOT NULL CHECK (delivery_mode IN ('STEERED', 'COALESCED', 'WAKE_FALLBACK')),
    payload_sha256 CHAR(64) NOT NULL,
    delivered_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (clarification_id, payload_sha256)
);

CREATE INDEX task_clarification_deliveries_by_clarification
    ON shiftwork_work.task_clarification_deliveries (clarification_id, delivered_at DESC);

-- 5. 4-Layer Wakeup Requests & No-Progress Throttle State
CREATE TABLE shiftwork_work.task_wakeup_requests (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    wake_reason TEXT NOT NULL CHECK (wake_reason IN (
        'MENTION', 'COMMENT', 'CLARIFICATION_ANSWERED', 'ASSIGNED', 'BLOCKERS_RESOLVED'
    )),
    idempotency_key VARCHAR(160),
    source_message_id UUID REFERENCES shiftwork_work.chat_messages (id) ON DELETE SET NULL,
    source_clarification_id UUID REFERENCES shiftwork_work.task_clarifications (id) ON DELETE SET NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'DISPATCHED', 'COALESCED', 'THROTTLED', 'CANCELLED')),
    coalesced_count INTEGER NOT NULL DEFAULT 1 CHECK (coalesced_count >= 1),
    no_progress_streak INTEGER NOT NULL DEFAULT 0 CHECK (no_progress_streak >= 0),
    suppression_reason VARCHAR(200),
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    context_notes JSONB NOT NULL DEFAULT '[]'::jsonb,
    eligible_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    dispatched_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX task_wakeup_requests_one_pending_per_agent_task
    ON shiftwork_work.task_wakeup_requests (agent_id, task_id)
    WHERE status = 'PENDING';

CREATE UNIQUE INDEX task_wakeup_requests_unique_idempotency
    ON shiftwork_work.task_wakeup_requests (company_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL AND status IN ('PENDING', 'DISPATCHED');

CREATE INDEX task_wakeup_requests_due
    ON shiftwork_work.task_wakeup_requests (status, eligible_at)
    WHERE status IN ('PENDING', 'THROTTLED');

CREATE TABLE shiftwork_work.task_agent_wake_state (
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    no_progress_streak INTEGER NOT NULL DEFAULT 0 CHECK (no_progress_streak >= 0),
    throttled_until TIMESTAMPTZ,
    last_progress_at TIMESTAMPTZ,
    last_evaluated_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (task_id, agent_id),
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE
);
