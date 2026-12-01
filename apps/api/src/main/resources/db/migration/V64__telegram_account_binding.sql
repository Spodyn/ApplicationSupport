CREATE TABLE telegram_account_bindings (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE RESTRICT,
    account_user_id BIGINT NOT NULL CHECK (account_user_id > 0),
    automatic_discovery BOOLEAN NOT NULL DEFAULT TRUE,
    bound_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE telegram_account_delivery_parts (
    message_id UUID NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    part_key VARCHAR(64) NOT NULL,
    external_message_id BIGINT,
    PRIMARY KEY (message_id, part_key),
    CHECK (external_message_id IS NULL OR external_message_id > 0)
);

CREATE TABLE telegram_attachment_jobs (
    attachment_id UUID PRIMARY KEY REFERENCES attachments(id) ON DELETE CASCADE,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 8),
    due_at TIMESTAMPTZ,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX idx_telegram_attachment_jobs_due ON telegram_attachment_jobs (due_at, attachment_id)
    WHERE due_at IS NOT NULL;

CREATE TABLE telegram_account_reply_targets (
    message_id UUID PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE,
    external_message_id BIGINT NOT NULL CHECK (external_message_id > 0)
);
