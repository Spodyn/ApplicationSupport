-- Owner decision 2026-12-18: one installation (one company) has a separate sender mode for Slack and for Teams.
-- BOT is the default; SUPPORT_ACCOUNT (one shared OAuth account connected by an admin) is not selectable yet.
-- Per provider only: no channel and no customer scope, and no secret material.

CREATE TABLE integration_sender_modes (
    provider VARCHAR(32) PRIMARY KEY,
    mode VARCHAR(32) NOT NULL DEFAULT 'BOT',
    version BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_integration_sender_modes_provider CHECK (provider IN ('SLACK', 'TEAMS')),
    CONSTRAINT chk_integration_sender_modes_mode CHECK (mode IN ('BOT', 'SUPPORT_ACCOUNT'))
);

INSERT INTO integration_sender_modes (provider) VALUES ('SLACK'), ('TEAMS');
