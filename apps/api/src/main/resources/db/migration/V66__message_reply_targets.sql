-- Providers that quote a specific message need its identity again for delivery retries and later edits.
-- Slack replies are expressed by the thread key and Telegram keeps telegram_account_reply_targets.
CREATE TABLE message_reply_targets (
    message_id UUID PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE,
    provider_message_ref VARCHAR(255) NOT NULL CHECK (provider_message_ref <> '')
);
