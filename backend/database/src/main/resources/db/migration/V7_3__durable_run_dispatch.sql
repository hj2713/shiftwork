ALTER TABLE shiftwork_work.task_runs
    ADD COLUMN requested_connection_id UUID,
    ADD COLUMN scheduled_for TIMESTAMPTZ,
    ADD COLUMN dispatch_checked_at TIMESTAMPTZ;

ALTER TABLE shiftwork_work.task_runs ADD CONSTRAINT task_runs_schedule_occurrence
    CHECK (trigger_kind <> 'SCHEDULED' OR (task_id IS NOT NULL AND scheduled_for IS NOT NULL));

CREATE UNIQUE INDEX task_runs_one_scheduled_occurrence
    ON shiftwork_work.task_runs (task_id, scheduled_for) WHERE trigger_kind = 'SCHEDULED';

CREATE INDEX task_runs_by_dispatch_check
    ON shiftwork_work.task_runs (dispatch_checked_at ASC NULLS FIRST, created_at, id)
    WHERE status = 'QUEUED_NO_CONNECTION' AND packet_payload IS NOT NULL;

CREATE INDEX tasks_by_due_time
    ON shiftwork_work.tasks (due_at, id)
    WHERE due_at IS NOT NULL AND active_run_id IS NULL AND status IN ('TODO', 'IN_PROGRESS');
