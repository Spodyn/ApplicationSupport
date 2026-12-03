-- DEC-EMAIL-CHANNEL-001: an IMAP/SMTP mailbox is a support channel provider.
-- One integration is one mailbox; every sender address is a channel mapped to a Customer.

ALTER TABLE integrations DROP CONSTRAINT chk_integrations_provider;
ALTER TABLE integrations ADD CONSTRAINT chk_integrations_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL'));

ALTER TABLE inbound_events DROP CONSTRAINT ck_inbound_events_provider;
ALTER TABLE inbound_events ADD CONSTRAINT ck_inbound_events_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL'));

ALTER TABLE cases DROP CONSTRAINT ck_cases_provider;
ALTER TABLE cases ADD CONSTRAINT ck_cases_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL'));

ALTER TABLE analytics_daily_case_metrics DROP CONSTRAINT ck_analytics_daily_case_metrics_provider;
ALTER TABLE analytics_daily_case_metrics ADD CONSTRAINT ck_analytics_daily_case_metrics_provider
    CHECK (provider IS NULL OR provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL'));

ALTER TABLE channels DROP CONSTRAINT chk_channels_grouping_strategy;
ALTER TABLE channels ADD CONSTRAINT chk_channels_grouping_strategy
    CHECK (grouping_strategy IN (
        'SLACK_ROOT_THREAD',
        'TEAMS_ROOT_REPLIES',
        'TELEGRAM_TOPIC',
        'TELEGRAM_CHAT_ACTIVE_CASE',
        'EMAIL_THREAD'
    ));

CREATE TABLE email_mailboxes (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    address VARCHAR(254) NOT NULL,
    imap_host VARCHAR(253) NOT NULL,
    imap_port INTEGER NOT NULL,
    imap_security VARCHAR(16) NOT NULL,
    smtp_host VARCHAR(253) NOT NULL,
    smtp_port INTEGER NOT NULL,
    smtp_security VARCHAR(16) NOT NULL,
    username VARCHAR(320) NOT NULL,
    password_ciphertext BYTEA NOT NULL,
    folder VARCHAR(200) NOT NULL DEFAULT 'INBOX',
    -- New senders are mapped to this Customer until an administrator remaps them, so no e-mail is lost.
    default_customer_id UUID NOT NULL REFERENCES customers(id) ON DELETE RESTRICT,
    uid_validity BIGINT,
    last_uid BIGINT NOT NULL DEFAULT 0,
    monitoring_since TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    next_poll_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    poll_failures INTEGER NOT NULL DEFAULT 0,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    last_poll_at TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    version BIGINT NOT NULL DEFAULT 0,
    updated_by UUID REFERENCES users(id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT uq_email_mailboxes_address UNIQUE (address),
    CONSTRAINT chk_email_mailboxes_address CHECK (address = lower(btrim(address)) AND position('@' IN address) > 1),
    CONSTRAINT chk_email_mailboxes_imap_port CHECK (imap_port BETWEEN 1 AND 65535),
    CONSTRAINT chk_email_mailboxes_smtp_port CHECK (smtp_port BETWEEN 1 AND 65535),
    CONSTRAINT chk_email_mailboxes_imap_security CHECK (imap_security IN ('SSL_TLS', 'STARTTLS')),
    CONSTRAINT chk_email_mailboxes_smtp_security CHECK (smtp_security IN ('SSL_TLS', 'STARTTLS')),
    CONSTRAINT chk_email_mailboxes_hosts CHECK (
        imap_host = btrim(imap_host) AND length(imap_host) > 0
        AND smtp_host = btrim(smtp_host) AND length(smtp_host) > 0),
    CONSTRAINT chk_email_mailboxes_username CHECK (username = btrim(username) AND length(username) > 0),
    CONSTRAINT chk_email_mailboxes_folder CHECK (folder = btrim(folder) AND length(folder) > 0),
    CONSTRAINT chk_email_mailboxes_last_uid CHECK (last_uid >= 0),
    CONSTRAINT chk_email_mailboxes_lease CHECK ((lease_token IS NULL) = (lease_until IS NULL))
);

CREATE INDEX idx_email_mailboxes_due ON email_mailboxes (next_poll_at, integration_id);

-- Maps every known RFC 5322 Message-ID (received and sent) to the thread that owns it,
-- so a reply joins its Case through In-Reply-To/References and a new e-mail starts a new one.
CREATE TABLE email_thread_index (
    integration_id UUID NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
    message_key VARCHAR(255) NOT NULL,
    thread_key VARCHAR(255) NOT NULL,
    sender_address VARCHAR(254) NOT NULL,
    subject VARCHAR(500),
    outbound BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT pk_email_thread_index PRIMARY KEY (integration_id, message_key)
);

CREATE INDEX idx_email_thread_index_thread ON email_thread_index (integration_id, thread_key, created_at);

-- Inbound attachment bytes are fetched from IMAP after the Message is persisted, then quarantined and scanned.
CREATE TABLE email_attachment_jobs (
    attachment_id UUID PRIMARY KEY REFERENCES attachments(id) ON DELETE CASCADE,
    integration_id UUID NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
    uid_validity BIGINT NOT NULL,
    uid BIGINT NOT NULL,
    part_path VARCHAR(64) NOT NULL,
    due_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT chk_email_attachment_jobs_part CHECK (part_path ~ '^[0-9]+(\.[0-9]+)*$'),
    CONSTRAINT chk_email_attachment_jobs_lease CHECK ((lease_token IS NULL) = (lease_until IS NULL))
);

CREATE INDEX idx_email_attachment_jobs_due ON email_attachment_jobs (due_at, attachment_id) WHERE due_at IS NOT NULL;
