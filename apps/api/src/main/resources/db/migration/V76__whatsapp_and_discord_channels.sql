-- DEC-WHATSAPP-CHANNEL-001 / DEC-DISCORD-CHANNEL-001: WhatsApp Business (Cloud API) and Discord are support channel
-- providers. Credentials stay in the integration secret store (secret_ref); only identifiers are stored here.

ALTER TABLE integrations DROP CONSTRAINT chk_integrations_provider;
ALTER TABLE integrations ADD CONSTRAINT chk_integrations_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD'));

ALTER TABLE inbound_events DROP CONSTRAINT ck_inbound_events_provider;
ALTER TABLE inbound_events ADD CONSTRAINT ck_inbound_events_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD'));

ALTER TABLE cases DROP CONSTRAINT ck_cases_provider;
ALTER TABLE cases ADD CONSTRAINT ck_cases_provider
    CHECK (provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD'));

ALTER TABLE analytics_daily_case_metrics DROP CONSTRAINT ck_analytics_daily_case_metrics_provider;
ALTER TABLE analytics_daily_case_metrics ADD CONSTRAINT ck_analytics_daily_case_metrics_provider
    CHECK (provider IS NULL OR provider IN ('SLACK', 'TEAMS', 'TELEGRAM', 'EMAIL', 'WHATSAPP', 'DISCORD'));

ALTER TABLE channels DROP CONSTRAINT chk_channels_grouping_strategy;
ALTER TABLE channels ADD CONSTRAINT chk_channels_grouping_strategy
    CHECK (grouping_strategy IN (
        'SLACK_ROOT_THREAD',
        'TEAMS_ROOT_REPLIES',
        'TELEGRAM_TOPIC',
        'TELEGRAM_CHAT_ACTIVE_CASE',
        'EMAIL_THREAD',
        'WHATSAPP_CONTACT',
        'DISCORD_ROOT_THREAD'
    ));

-- One integration is one WhatsApp business phone number; every customer number writing to it is a channel.
CREATE TABLE whatsapp_numbers (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    phone_number_id VARCHAR(32) NOT NULL,
    display_phone_number VARCHAR(32) NOT NULL,
    default_customer_id UUID NOT NULL REFERENCES customers(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_whatsapp_numbers_phone_number UNIQUE (phone_number_id),
    CONSTRAINT chk_whatsapp_numbers_phone_number_id CHECK (phone_number_id ~ '^[0-9]{5,32}$')
);

-- One integration is one Discord server (guild) with the application's bot. Only one application instance holds
-- the gateway connection at a time (lease); the session is resumed by that instance after a short drop.
CREATE TABLE discord_servers (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    application_id VARCHAR(20) NOT NULL,
    guild_id VARCHAR(20) NOT NULL,
    default_customer_id UUID REFERENCES customers(id),
    gateway_owner UUID,
    gateway_lease_until TIMESTAMPTZ,
    gateway_connected_at TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_discord_servers_guild UNIQUE (guild_id),
    CONSTRAINT chk_discord_servers_ids CHECK (application_id ~ '^[0-9]{17,20}$' AND guild_id ~ '^[0-9]{17,20}$')
);

-- Threads seen under monitored Discord channels: a thread's messages belong to its parent channel's Case and
-- replies are posted into the thread.
CREATE TABLE discord_threads (
    integration_id UUID NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
    thread_id VARCHAR(20) NOT NULL,
    parent_channel_id VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (integration_id, thread_id)
);
