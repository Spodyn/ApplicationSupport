-- DEC-CUSTOMER-HISTORY-001: one team-visible note per customer (for example "klient premium, eskalować do Ani").
-- Additive and nullable, so the previous application version keeps working against this schema.
ALTER TABLE customers
    ADD COLUMN team_note TEXT NULL,
    ADD COLUMN team_note_updated_at TIMESTAMPTZ NULL,
    ADD COLUMN team_note_updated_by UUID NULL,
    ADD COLUMN team_note_version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT fk_customers_team_note_updated_by FOREIGN KEY (team_note_updated_by) REFERENCES users(id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_customers_team_note_length CHECK (team_note IS NULL OR char_length(team_note) BETWEEN 1 AND 2000);
