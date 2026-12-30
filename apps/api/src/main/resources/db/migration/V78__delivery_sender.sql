-- Owner decision 2026-12-18: every outbound Message keeps the sender snapshot taken when the reply was queued.
-- Existing and system Messages are BOT; a NULL sender_version means "no version to compare" (legacy/system BOT).
-- Additive and N-1 compatible: older code inserts without these columns and gets the BOT default.
-- The identity reference is an opaque internal reference, never a token or secret.

ALTER TABLE messages
    ADD COLUMN sender_mode VARCHAR(32) NOT NULL DEFAULT 'BOT',
    ADD COLUMN sender_version BIGINT,
    ADD COLUMN sender_identity_ref VARCHAR(128),
    ADD CONSTRAINT chk_messages_sender_mode CHECK (sender_mode IN ('BOT', 'SUPPORT_ACCOUNT'));
