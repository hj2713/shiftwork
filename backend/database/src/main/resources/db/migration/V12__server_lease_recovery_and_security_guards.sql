ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN server_claim_id UUID;

CREATE INDEX task_runs_by_server_lease_deadline
    ON shiftwork_work.task_runs (lease_expires_at)
    WHERE status = 'RUNNING' AND runner_id IS NULL AND lease_expires_at IS NOT NULL;

ALTER TABLE shiftwork_runtime.oauth_login_states
    ADD COLUMN reconnect_connection_id UUID REFERENCES shiftwork_runtime.ai_connections(id) ON DELETE CASCADE;
