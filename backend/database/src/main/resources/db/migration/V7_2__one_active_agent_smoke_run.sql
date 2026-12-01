CREATE UNIQUE INDEX task_runs_one_active_smoke_per_agent
    ON shiftwork_work.task_runs (agent_id)
    WHERE trigger_kind = 'TEST' AND status IN (
        'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL'
    );
