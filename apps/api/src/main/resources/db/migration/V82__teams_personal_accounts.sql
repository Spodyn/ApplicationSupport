-- DEC-TEAMS-PERSONAL-001: one integration is one personal Microsoft account signed in to Teams. Its session stays
-- encrypted in provider_installed_secrets; only identifiers and connection state are stored here.

ALTER TABLE integrations DROP CONSTRAINT chk_integrations_provider;
ALTER TABLE integrations ADD CONSTRAINT chk_integrations_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD', 'TEAMS_PERSONAL'));

ALTER TABLE inbound_events DROP CONSTRAINT ck_inbound_events_provider;
ALTER TABLE inbound_events ADD CONSTRAINT ck_inbound_events_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD', 'TEAMS_PERSONAL'));

ALTER TABLE cases DROP CONSTRAINT ck_cases_provider;
ALTER TABLE cases ADD CONSTRAINT ck_cases_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD', 'TEAMS_PERSONAL'));

ALTER TABLE analytics_daily_case_metrics DROP CONSTRAINT ck_analytics_daily_case_metrics_provider;
ALTER TABLE analytics_daily_case_metrics ADD CONSTRAINT ck_analytics_daily_case_metrics_provider
    CHECK (provider IS NULL OR provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD', 'TEAMS_PERSONAL'));

ALTER TABLE channels DROP CONSTRAINT chk_channels_grouping_strategy;
ALTER TABLE channels ADD CONSTRAINT chk_channels_grouping_strategy
    CHECK (grouping_strategy IN (
        'SLACK_ROOT_THREAD',
        'TEAMS_ROOT_REPLIES',
        'TELEGRAM_TOPIC',
        'TELEGRAM_CHAT_ACTIVE_CASE',
        'EMAIL_THREAD',
        'WHATSAPP_CONTACT',
        'DISCORD_ROOT_THREAD',
        'TEAMS_PERSONAL_CHAT'
    ));

-- Only one application instance runs an account at a time (lease).
CREATE TABLE teams_personal_accounts (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    default_customer_id UUID NOT NULL REFERENCES customers(id),
    account_ref VARCHAR(255),
    account_name VARCHAR(255),
    owner UUID,
    lease_until TIMESTAMPTZ,
    connected_at TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_teams_personal_accounts_account UNIQUE (account_ref)
);

-- When a chat was turned on. Messages older than this are never read into the inbox; turning a chat off removes
-- the row, so turning it on again starts from that moment.
CREATE TABLE teams_personal_approvals (
    integration_id UUID NOT NULL REFERENCES teams_personal_accounts(integration_id) ON DELETE CASCADE,
    external_chat_id VARCHAR(255) NOT NULL,
    approved_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (integration_id, external_chat_id)
);
