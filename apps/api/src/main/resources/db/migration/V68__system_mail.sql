-- System e-mail (DEC-SYSTEM-MAIL-001): one administrator-managed SMTP transport for account
-- e-mail (password reset, invitations) and SLA/operational notification e-mail.
-- The SMTP password and any one-time link carried by a queued e-mail are stored only as
-- AES-GCM ciphertext; account e-mail plaintext is erased once the delivery is terminal.

CREATE TABLE mail_settings (
    id SMALLINT PRIMARY KEY DEFAULT 1,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    host VARCHAR(253),
    port INTEGER NOT NULL DEFAULT 587,
    security VARCHAR(16) NOT NULL DEFAULT 'STARTTLS',
    username VARCHAR(320),
    password_ciphertext BYTEA,
    from_address VARCHAR(320),
    from_name VARCHAR(120),
    reply_to VARCHAR(320),
    last_test_at TIMESTAMPTZ,
    last_test_outcome VARCHAR(16),
    last_test_error_code VARCHAR(64),
    version BIGINT NOT NULL DEFAULT 1,
    updated_by UUID REFERENCES users(id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_mail_settings_singleton CHECK (id = 1),
    CONSTRAINT chk_mail_settings_port CHECK (port BETWEEN 1 AND 65535),
    CONSTRAINT chk_mail_settings_security CHECK (security IN ('STARTTLS', 'SSL_TLS', 'NONE')),
    CONSTRAINT chk_mail_settings_test_outcome
        CHECK (last_test_outcome IS NULL OR last_test_outcome IN ('SENT', 'FAILED')),
    CONSTRAINT chk_mail_settings_enabled_complete
        CHECK (NOT enabled OR (host IS NOT NULL AND from_address IS NOT NULL)),
    CONSTRAINT chk_mail_settings_version CHECK (version >= 1)
);

INSERT INTO mail_settings (id) VALUES (1);

CREATE TABLE mail_notification_rules (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    name VARCHAR(160) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    event_types JSONB NOT NULL DEFAULT '[]'::jsonb,
    severity_filters JSONB NOT NULL DEFAULT '[]'::jsonb,
    recipients JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_mail_rules_name CHECK (name = btrim(name) AND length(name) > 0),
    CONSTRAINT chk_mail_rules_event_types CHECK (jsonb_typeof(event_types) = 'array'),
    CONSTRAINT chk_mail_rules_severity CHECK (jsonb_typeof(severity_filters) = 'array'),
    CONSTRAINT chk_mail_rules_recipients
        CHECK (jsonb_typeof(recipients) = 'array' AND jsonb_array_length(recipients) > 0),
    CONSTRAINT uq_mail_rules_name UNIQUE (name) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE mail_deliveries (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    deduplication_key VARCHAR(512) NOT NULL,
    category VARCHAR(16) NOT NULL,
    template VARCHAR(64) NOT NULL,
    recipient VARCHAR(320) NOT NULL,
    locale VARCHAR(8) NOT NULL,
    rule_id UUID REFERENCES mail_notification_rules(id) ON DELETE SET NULL,
    user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    payload_ciphertext BYTEA,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL,
    last_error_code VARCHAR(64),
    provider_message_id VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_mail_deliveries_dedup UNIQUE (deduplication_key),
    CONSTRAINT chk_mail_deliveries_category CHECK (category IN ('ACCOUNT', 'NOTIFICATION')),
    CONSTRAINT chk_mail_deliveries_status CHECK (status IN ('PENDING', 'SENDING', 'SENT', 'FAILED', 'EXPIRED')),
    CONSTRAINT chk_mail_deliveries_locale CHECK (locale IN ('pl', 'en')),
    CONSTRAINT chk_mail_deliveries_attempts CHECK (attempts >= 0),
    CONSTRAINT chk_mail_deliveries_terminal_payload
        CHECK (category <> 'ACCOUNT' OR status IN ('PENDING', 'SENDING') OR payload_ciphertext IS NULL)
);

CREATE INDEX idx_mail_deliveries_due
    ON mail_deliveries (next_attempt_at, id) WHERE status IN ('PENDING', 'SENDING');
CREATE INDEX idx_mail_deliveries_recent ON mail_deliveries (created_at DESC, id DESC);
