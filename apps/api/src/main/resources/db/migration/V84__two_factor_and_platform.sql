-- DEC-PLATFORM-001: optional two-factor sign-in, and the owner's control plane. Every company keeps its own isolated
-- deployment; the platform tables are used only in the owner's installation and never hold customer conversations.

CREATE TABLE user_two_factor (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    secret BYTEA NOT NULL,
    confirmed_at TIMESTAMPTZ,
    last_step BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE user_recovery_codes (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    code_hash VARCHAR(64) NOT NULL,
    PRIMARY KEY (user_id, code_hash)
);

CREATE TABLE platform_operators (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE platform_environments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    slug VARCHAR(31) NOT NULL UNIQUE CHECK (slug ~ '^[a-z][a-z0-9-]{1,29}[a-z0-9]$'),
    name VARCHAR(120) NOT NULL,
    port INTEGER NOT NULL UNIQUE,
    public_url VARCHAR(255) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'CREATING'
        CHECK (state IN ('CREATING', 'RUNNING', 'STOPPED', 'FAILED')),
    release VARCHAR(64),
    previous_release VARCHAR(64),
    active_users INTEGER,
    connected_providers INTEGER,
    healthy BOOLEAN,
    observed_at TIMESTAMPTZ,
    last_backup_at TIMESTAMPTZ,
    archived_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE platform_environment_admins (
    environment_id UUID NOT NULL REFERENCES platform_environments(id) ON DELETE CASCADE,
    email VARCHAR(320) NOT NULL,
    display_name VARCHAR(200) NOT NULL,
    activation_link BYTEA,
    link_expires_at TIMESTAMPTZ,
    invited_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (environment_id, email)
);

CREATE TABLE platform_jobs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id UUID NOT NULL REFERENCES platform_environments(id) ON DELETE CASCADE,
    kind VARCHAR(16) NOT NULL
        CHECK (kind IN ('CREATE', 'START', 'STOP', 'UPDATE', 'ROLLBACK', 'BACKUP', 'INVITE_ADMIN')),
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    status VARCHAR(16) NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'RUNNING', 'DONE', 'FAILED')),
    step VARCHAR(64),
    error_code VARCHAR(128),
    claim_token UUID,
    lease_until TIMESTAMPTZ,
    created_by UUID REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ
);
CREATE INDEX ix_platform_jobs_environment ON platform_jobs (environment_id, created_at DESC);
CREATE INDEX ix_platform_jobs_open ON platform_jobs (created_at) WHERE status IN ('QUEUED', 'RUNNING');

-- One row: what the server agent last reported about itself.
CREATE TABLE platform_agent_state (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    seen_at TIMESTAMPTZ NOT NULL,
    releases JSONB NOT NULL
);
