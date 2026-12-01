-- Post-Review Fixes (`B-10`, `B-11`): wakeup trace lineage, THROTTLED deduplication, coalesced idempotency tracking,
-- retry throttling, and clarification answer delivery SHA correlation.

ALTER TABLE shiftwork_work.task_wakeup_requests
    ADD COLUMN IF NOT EXISTS trace_id UUID,
    ADD COLUMN IF NOT EXISTS parent_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS hop_depth INTEGER NOT NULL DEFAULT 0 CHECK (hop_depth >= 0),
    ADD COLUMN IF NOT EXISTS retry_count INTEGER NOT NULL DEFAULT 0 CHECK (retry_count >= 0),
    ADD COLUMN IF NOT EXISTS clarification_payload_sha256 CHAR(64);

-- Collapse any duplicate THROTTLED rows per (agent_id, task_id) before creating partial unique index.
WITH ranked_throttled AS (
    SELECT id,
           row_number() OVER (
               PARTITION BY agent_id, task_id
               ORDER BY updated_at DESC, created_at DESC, id DESC
           ) AS rn
      FROM shiftwork_work.task_wakeup_requests
     WHERE status = 'THROTTLED'
)
UPDATE shiftwork_work.task_wakeup_requests w
   SET status = 'CANCELLED',
       suppression_reason = COALESCE(w.suppression_reason, 'COALESCED_THROTTLED_CLEANUP'),
       updated_at = clock_timestamp()
  FROM ranked_throttled r
 WHERE w.id = r.id
   AND r.rn > 1;

CREATE UNIQUE INDEX IF NOT EXISTS task_wakeup_requests_one_throttled_per_agent_task
    ON shiftwork_work.task_wakeup_requests (agent_id, task_id)
    WHERE status = 'THROTTLED';

CREATE TABLE IF NOT EXISTS shiftwork_work.task_wakeup_idempotency_keys (
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    idempotency_key VARCHAR(160) NOT NULL,
    wakeup_id UUID NOT NULL REFERENCES shiftwork_work.task_wakeup_requests (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (company_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS task_wakeup_idempotency_by_wakeup
    ON shiftwork_work.task_wakeup_idempotency_keys (wakeup_id);
