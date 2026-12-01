ALTER TABLE shiftwork_runtime.ai_connections
    ADD COLUMN oauth_access_expires_at TIMESTAMPTZ,
    ADD COLUMN oauth_refresh_rotated_at TIMESTAMPTZ,
    ADD COLUMN oauth_account_label VARCHAR(200);

CREATE TABLE shiftwork_runtime.oauth_login_states (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    label VARCHAR(120) NOT NULL CHECK (btrim(label) <> ''),
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    return_origin VARCHAR(255),
    state_hash CHAR(64) NOT NULL UNIQUE,
    code_verifier_encrypted BYTEA NOT NULL,
    code_verifier_iv BYTEA NOT NULL CHECK (octet_length(code_verifier_iv) = 12),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX oauth_login_states_expires ON shiftwork_runtime.oauth_login_states (expires_at)
    WHERE consumed_at IS NULL;
