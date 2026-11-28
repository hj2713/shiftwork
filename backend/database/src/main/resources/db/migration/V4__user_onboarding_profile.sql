ALTER TABLE shiftwork_auth.users
    ADD COLUMN project_type VARCHAR(40),
    ADD COLUMN work_style VARCHAR(40),
    ADD COLUMN onboarding_completed_at TIMESTAMPTZ;

ALTER TABLE shiftwork_auth.users
    ADD CONSTRAINT users_project_type_valid
        CHECK (project_type IS NULL OR project_type IN ('SOFTWARE', 'BUSINESS', 'CREATIVE_PROJECT', 'RESEARCH', 'OTHER')),
    ADD CONSTRAINT users_work_style_valid
        CHECK (work_style IS NULL OR work_style IN ('STEP_BY_STEP', 'PLAN_AHEAD', 'FLEXIBLE')),
    ADD CONSTRAINT users_onboarding_complete_fields
        CHECK (onboarding_completed_at IS NULL OR (project_type IS NOT NULL AND work_style IS NOT NULL));
