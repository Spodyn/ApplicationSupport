-- DEC-WEB-PUSH-001: Web Push notifications. A browser subscription belongs to one user; the endpoint is a
-- push-service capability URL and is never logged or returned. Deliveries carry metadata only (Case reference,
-- customer, channel) - never a customer message body - and expire after a day.
CREATE TABLE push_subscriptions (
    id              UUID         NOT NULL DEFAULT uuidv7(),
    user_id         UUID         NOT NULL,
    endpoint        TEXT         NOT NULL,
    p256dh          VARCHAR(128) NOT NULL,
    auth            VARCHAR(64)  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_success_at TIMESTAMPTZ  NULL,
    failure_count   INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT pk_push_subscriptions PRIMARY KEY (id),
    CONSTRAINT fk_push_subscriptions_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT uq_push_subscriptions_endpoint UNIQUE (endpoint),
    CONSTRAINT ck_push_subscriptions_endpoint CHECK (char_length(endpoint) BETWEEN 12 AND 2048 AND endpoint LIKE 'https://%')
);
CREATE INDEX idx_push_subscriptions_user ON push_subscriptions (user_id, created_at);

CREATE TABLE push_preferences (
    user_id         UUID        NOT NULL,
    new_case        BOOLEAN     NOT NULL DEFAULT TRUE,
    assigned        BOOLEAN     NOT NULL DEFAULT TRUE,
    customer_reply  BOOLEAN     NOT NULL DEFAULT TRUE,
    sla_warning     BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_push_preferences PRIMARY KEY (user_id),
    CONSTRAINT fk_push_preferences_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE push_deliveries (
    id                UUID         NOT NULL DEFAULT uuidv7(),
    deduplication_key VARCHAR(200) NOT NULL,
    user_id           UUID         NOT NULL,
    kind              VARCHAR(32)  NOT NULL,
    case_id           UUID         NULL,
    title             VARCHAR(200) NOT NULL,
    body              VARCHAR(300) NOT NULL,
    url               VARCHAR(500) NOT NULL,
    status            VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempts          INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    lease_until       TIMESTAMPTZ  NULL,
    expires_at        TIMESTAMPTZ  NOT NULL,
    sent_at           TIMESTAMPTZ  NULL,
    last_error_code   VARCHAR(64)  NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_push_deliveries PRIMARY KEY (id),
    CONSTRAINT uq_push_deliveries_dedup UNIQUE (deduplication_key),
    CONSTRAINT fk_push_deliveries_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_push_deliveries_kind CHECK (kind IN ('NEW_CASE', 'ASSIGNED', 'CUSTOMER_REPLY', 'SLA_WARNING')),
    CONSTRAINT ck_push_deliveries_status CHECK (status IN ('PENDING', 'SENDING', 'SENT', 'FAILED', 'EXPIRED')),
    CONSTRAINT ck_push_deliveries_url CHECK (url LIKE '/%')
);
CREATE INDEX idx_push_deliveries_due ON push_deliveries (next_attempt_at, id) WHERE status IN ('PENDING', 'SENDING');
