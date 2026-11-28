CREATE SCHEMA shiftwork_auth;
REVOKE ALL ON SCHEMA shiftwork_auth FROM PUBLIC;

CREATE TABLE shiftwork_auth.users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    auth_issuer TEXT NOT NULL,
    auth_subject UUID NOT NULL,
    email VARCHAR(254) NOT NULL,
    display_name VARCHAR(120),
    joined_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    profile_token_issued_at TIMESTAMPTZ NOT NULL,
    UNIQUE (auth_issuer, auth_subject)
);

CREATE TABLE shiftwork_auth.user_activity_days (
    user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    activity_day DATE NOT NULL,
    PRIMARY KEY (user_id, activity_day)
);
