-- DEC-PROVIDER-TELEGRAM-001: one Integration is one Telegram bot connected in Settings. The bot token and the webhook
-- secret stay encrypted in the integration secret store (secret_ref); only public identifiers are stored here.
CREATE TABLE telegram_bots (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    bot_id BIGINT NOT NULL CHECK (bot_id > 0),
    username VARCHAR(64) NOT NULL,
    reads_all_group_messages BOOLEAN NOT NULL,
    default_customer_id UUID NOT NULL REFERENCES customers(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_telegram_bots_bot UNIQUE (bot_id)
);

-- DEC-SENDER-MODE-001: the sender an administrator picked before the shared account was connected. It only becomes
-- the effective mode once that account is authorised; until then replies are still sent by the bot.
ALTER TABLE integration_sender_modes
    ADD COLUMN planned_mode VARCHAR(32),
    ADD CONSTRAINT chk_integration_sender_modes_planned CHECK (planned_mode IN ('BOT', 'SUPPORT_ACCOUNT'));

-- DEC-WHATSAPP-CHANNEL-001: the WhatsApp Business account of the number and whether USI registered the webhook itself.
ALTER TABLE whatsapp_numbers
    ADD COLUMN business_account_id VARCHAR(32),
    ADD COLUMN webhook_registered BOOLEAN NOT NULL DEFAULT FALSE;
