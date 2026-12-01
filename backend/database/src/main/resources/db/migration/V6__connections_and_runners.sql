CREATE SCHEMA shiftwork_runtime;
REVOKE ALL ON SCHEMA shiftwork_runtime FROM PUBLIC;

CREATE TABLE shiftwork_runtime.local_runners (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    name VARCHAR(120) NOT NULL CHECK (btrim(name) <> ''),
    hostname VARCHAR(255),
    device_os VARCHAR(60) NOT NULL DEFAULT 'unknown',
    runner_version VARCHAR(40) NOT NULL DEFAULT '0.1.0',
    token_hash CHAR(64) NOT NULL UNIQUE,
    token_prefix VARCHAR(16) NOT NULL,
    supported_providers JSONB NOT NULL DEFAULT '["OPENAI","ANTHROPIC","GEMINI"]'::jsonb,
    capabilities_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    status TEXT NOT NULL DEFAULT 'OFFLINE' CHECK (status IN ('ONLINE', 'OFFLINE', 'REVOKED')),
    last_heartbeat_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX local_runners_by_owner ON shiftwork_runtime.local_runners (owner_user_id, status);

CREATE TABLE shiftwork_runtime.runner_pairing_codes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    code_hash CHAR(64) NOT NULL UNIQUE,
    runner_label VARCHAR(120) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE shiftwork_runtime.ai_connections (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    scope TEXT NOT NULL CHECK (scope IN ('USER_PERSONAL', 'COMPANY_SHARED_ORG_API', 'DEPARTMENT_ORG_API')),
    owner_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    department_id UUID, -- FK added in V9
    bound_runner_id UUID REFERENCES shiftwork_runtime.local_runners (id) ON DELETE SET NULL,
    label VARCHAR(120) NOT NULL CHECK (btrim(label) <> ''),
    provider TEXT NOT NULL CHECK (provider IN ('OPENAI', 'ANTHROPIC', 'GEMINI', 'CUSTOM_OPENAI_COMPATIBLE', 'MANUAL')),
    auth_kind TEXT NOT NULL CHECK (auth_kind IN (
        'LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY', 'SERVER_API_KEY', 'CLOUD_SIWC_OAUTH', 'MANUAL_HANDOFF'
    )),
    encrypted_secret BYTEA,
    secret_iv BYTEA,
    secret_last4 VARCHAR(8),
    base_url VARCHAR(500),
    default_model VARCHAR(120),
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    health TEXT NOT NULL DEFAULT 'UNVERIFIED'
        CHECK (health IN ('HEALTHY', 'NEEDS_REAUTH', 'RATE_LIMITED', 'OFFLINE', 'DISABLED', 'UNVERIFIED')),
    last_error_kind TEXT,
    health_message VARCHAR(500),
    rate_limit_reset_at TIMESTAMPTZ,
    last_verified_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ai_connections_secret_storage CHECK (
        (auth_kind IN ('LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY', 'MANUAL_HANDOFF')
            AND encrypted_secret IS NULL AND secret_iv IS NULL AND secret_last4 IS NULL)
        OR (auth_kind IN ('SERVER_API_KEY', 'CLOUD_SIWC_OAUTH')
            AND encrypted_secret IS NOT NULL AND secret_iv IS NOT NULL AND octet_length(secret_iv) = 12)
    ),
    -- Strict legal & tenant isolation invariant enforced at DB level:
    CONSTRAINT ai_connections_scope_ownership CHECK (
        (scope = 'USER_PERSONAL' AND owner_user_id IS NOT NULL AND company_id IS NULL AND department_id IS NULL) OR
        (scope = 'COMPANY_SHARED_ORG_API' AND company_id IS NOT NULL AND department_id IS NULL AND auth_kind IN ('SERVER_API_KEY')) OR
        (scope = 'DEPARTMENT_ORG_API' AND company_id IS NOT NULL AND department_id IS NOT NULL AND auth_kind IN ('SERVER_API_KEY'))
    )
);

CREATE UNIQUE INDEX ai_connections_one_personal_default
    ON shiftwork_runtime.ai_connections (owner_user_id)
    WHERE scope = 'USER_PERSONAL' AND is_default = TRUE;

CREATE UNIQUE INDEX ai_connections_one_company_default
    ON shiftwork_runtime.ai_connections (company_id)
    WHERE scope = 'COMPANY_SHARED_ORG_API' AND is_default = TRUE;

CREATE INDEX ai_connections_by_owner ON shiftwork_runtime.ai_connections (owner_user_id);
CREATE INDEX ai_connections_by_company ON shiftwork_runtime.ai_connections (company_id);

ALTER TABLE shiftwork_agent.agents
    ADD CONSTRAINT agents_override_connection_fk
    FOREIGN KEY (override_connection_id) REFERENCES shiftwork_runtime.ai_connections (id) ON DELETE SET NULL;

ALTER TABLE shiftwork_runtime.runner_pairing_codes
    ADD COLUMN paired_runner_id UUID UNIQUE REFERENCES shiftwork_runtime.local_runners (id);

ALTER TABLE shiftwork_agent.agents ADD CONSTRAINT agents_runner_fk
    FOREIGN KEY (runner_id) REFERENCES shiftwork_runtime.local_runners (id) ON DELETE SET NULL;
