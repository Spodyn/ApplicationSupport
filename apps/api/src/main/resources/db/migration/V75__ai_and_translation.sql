-- DEC-AI-GEMINI-001 / DEC-TRANSLATION-001: optional AI assistance and on-click translation.
-- Both are off by default; provider keys live in server secrets, never in the database.

CREATE TABLE ai_settings (
    id SMALLINT PRIMARY KEY DEFAULT 1,
    ai_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    translation_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    translation_monthly_limit INTEGER NOT NULL DEFAULT 500000,
    topics JSONB NOT NULL DEFAULT '["Awaria", "Błąd", "Pytanie", "Rozliczenia", "Dostęp i konta", "Prośba o funkcję", "Inne"]'::jsonb,
    version BIGINT NOT NULL DEFAULT 1,
    updated_by UUID REFERENCES users(id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_settings_singleton CHECK (id = 1),
    CONSTRAINT chk_ai_settings_translation_limit CHECK (translation_monthly_limit BETWEEN 1000 AND 100000000),
    CONSTRAINT chk_ai_settings_topics CHECK (jsonb_typeof(topics) = 'array' AND jsonb_array_length(topics) <= 30),
    CONSTRAINT chk_ai_settings_version CHECK (version >= 1)
);

INSERT INTO ai_settings (id) VALUES (1);

-- Background classification of new Cases: an urgency flag and one topic from the administrator's list.
CREATE TABLE case_ai_insights (
    case_id UUID PRIMARY KEY REFERENCES cases(id) ON DELETE CASCADE,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    topic VARCHAR(60),
    urgent BOOLEAN,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    classified_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_case_ai_insights_status CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT chk_case_ai_insights_attempts CHECK (attempts >= 0),
    CONSTRAINT chk_case_ai_insights_done CHECK (status <> 'DONE' OR (urgent IS NOT NULL AND classified_at IS NOT NULL))
);

CREATE INDEX idx_case_ai_insights_due ON case_ai_insights (next_attempt_at) WHERE status IN ('PENDING', 'RUNNING');
CREATE INDEX idx_case_ai_insights_topic ON case_ai_insights (topic) WHERE topic IS NOT NULL;

-- Translations are stored so reopening a conversation costs nothing. INBOUND rows translate a customer message on
-- request; OUTBOUND rows keep the agent's original text of a reply that was sent translated.
CREATE TABLE message_translations (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    message_id UUID NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    direction VARCHAR(8) NOT NULL,
    source_language VARCHAR(8),
    target_language VARCHAR(8) NOT NULL,
    text TEXT NOT NULL,
    characters INTEGER NOT NULL DEFAULT 0,
    created_by UUID REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_message_translations_direction CHECK (direction IN ('INBOUND', 'OUTBOUND')),
    CONSTRAINT chk_message_translations_language CHECK (target_language ~ '^[a-z]{2,3}$'
        AND (source_language IS NULL OR source_language ~ '^[a-z]{2,3}$')),
    CONSTRAINT chk_message_translations_characters CHECK (characters >= 0),
    CONSTRAINT uq_message_translations UNIQUE (message_id, direction, target_language)
);

-- Characters sent to the translation provider per calendar month (UTC), checked against the hard monthly limit.
CREATE TABLE translation_usage (
    month DATE PRIMARY KEY,
    characters BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_translation_usage_month CHECK (date_trunc('month', month) = month),
    CONSTRAINT chk_translation_usage_characters CHECK (characters >= 0)
);

-- DEC-AI-GEMINI-001: routing rules may also match the AI topic once a new Case has been classified.
ALTER TABLE assignment_rules ADD COLUMN topics TEXT[] NOT NULL DEFAULT '{}';
