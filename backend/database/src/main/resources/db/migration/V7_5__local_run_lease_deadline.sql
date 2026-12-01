ALTER TABLE shiftwork_work.task_runs ADD COLUMN lease_expires_at TIMESTAMPTZ;

UPDATE shiftwork_work.task_runs
SET lease_expires_at = coalesce(started_at, created_at) + interval '1 hour 1 minute'
WHERE status = 'RUNNING'
  AND auth_kind IN ('LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY');

CREATE INDEX task_runs_by_lease_deadline
    ON shiftwork_work.task_runs (lease_expires_at, runner_id)
    WHERE status = 'RUNNING' AND lease_expires_at IS NOT NULL;
