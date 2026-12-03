-- Owner decision 2026-12-03 (DEC-SEARCH-MESSAGE-BODY-001): inbox search also matches
-- partial, case-insensitive text in Case messages and internal notes.
-- pg_trgm is a trusted PostgreSQL extension, so the application owner can create it.
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX idx_messages_body_search
    ON messages USING gin (lower(body) gin_trgm_ops)
    WHERE deleted_at IS NULL AND body IS NOT NULL;

CREATE INDEX idx_case_internal_notes_body_search
    ON case_internal_notes USING gin (lower(body) gin_trgm_ops);
