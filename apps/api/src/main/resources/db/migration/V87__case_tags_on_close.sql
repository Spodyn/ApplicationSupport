-- DEC-AI-CASE-TAGS-001: when a Case is resolved, AI may give it one tag from the administrator's list for statistics.
-- Off by default and switched separately from the assistant.
ALTER TABLE ai_settings ADD COLUMN tag_on_close BOOLEAN NOT NULL DEFAULT FALSE;

-- One row per Case. resolved_at says which closure the tag describes: a Case closed again is tagged again.
CREATE TABLE case_ai_tags (
    case_id UUID PRIMARY KEY REFERENCES cases(id) ON DELETE CASCADE,
    resolved_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    tag VARCHAR(60),
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    tagged_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_case_ai_tags_status CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT chk_case_ai_tags_attempts CHECK (attempts >= 0),
    CONSTRAINT chk_case_ai_tags_done CHECK (status <> 'DONE' OR tagged_at IS NOT NULL)
);

CREATE INDEX idx_case_ai_tags_due ON case_ai_tags (next_attempt_at) WHERE status IN ('PENDING', 'RUNNING');
