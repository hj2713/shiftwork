ALTER TABLE shiftwork_runtime.ai_connections
    DROP CONSTRAINT IF EXISTS ai_connections_auth_kind_check;

ALTER TABLE shiftwork_runtime.ai_connections
    ADD CONSTRAINT ai_connections_auth_kind_check CHECK (auth_kind IN (
        'LOCAL_CHATGPT_SUBSCRIPTION',
        'LOCAL_CLAUDE_SUBSCRIPTION',
        'LOCAL_ANTIGRAVITY_SUBSCRIPTION',
        'LOCAL_API_KEY',
        'SERVER_API_KEY',
        'CLOUD_SIWC_OAUTH',
        'MANUAL_HANDOFF'
    ));

ALTER TABLE shiftwork_runtime.ai_connections
    DROP CONSTRAINT IF EXISTS ai_connections_secret_storage;

ALTER TABLE shiftwork_runtime.ai_connections
    ADD CONSTRAINT ai_connections_secret_storage CHECK (
        (auth_kind IN (
            'LOCAL_CHATGPT_SUBSCRIPTION',
            'LOCAL_CLAUDE_SUBSCRIPTION',
            'LOCAL_ANTIGRAVITY_SUBSCRIPTION',
            'LOCAL_API_KEY',
            'MANUAL_HANDOFF'
        ) AND encrypted_secret IS NULL AND secret_iv IS NULL AND secret_last4 IS NULL)
        OR (auth_kind IN ('SERVER_API_KEY', 'CLOUD_SIWC_OAUTH')
            AND encrypted_secret IS NOT NULL AND secret_iv IS NOT NULL AND octet_length(secret_iv) = 12)
    );

ALTER TABLE shiftwork_work.task_runs
    DROP CONSTRAINT IF EXISTS task_runs_auth_kind_check;

ALTER TABLE shiftwork_work.task_runs
    ADD CONSTRAINT task_runs_auth_kind_check CHECK (auth_kind IN (
        'LOCAL_CHATGPT_SUBSCRIPTION',
        'LOCAL_CLAUDE_SUBSCRIPTION',
        'LOCAL_ANTIGRAVITY_SUBSCRIPTION',
        'LOCAL_API_KEY',
        'SERVER_API_KEY',
        'CLOUD_SIWC_OAUTH',
        'MANUAL_HANDOFF'
    ));
