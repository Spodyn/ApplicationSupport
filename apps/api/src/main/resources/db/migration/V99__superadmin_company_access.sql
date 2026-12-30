-- DEC-SUPERADMIN-COMPANY-ACCESS-001: the superadmin enters a company with a one-time link made by the server agent.
ALTER TABLE account_action_tokens DROP CONSTRAINT ck_account_action_token_type;
ALTER TABLE account_action_tokens ADD CONSTRAINT ck_account_action_token_type
    CHECK (token_type IN ('INVITATION', 'PASSWORD_RESET', 'PLATFORM_ENTRY'));

ALTER TABLE platform_jobs DROP CONSTRAINT platform_jobs_kind_check;
ALTER TABLE platform_jobs ADD CONSTRAINT platform_jobs_kind_check
    CHECK (kind IN ('CREATE', 'START', 'STOP', 'UPDATE', 'ROLLBACK', 'BACKUP', 'INVITE_ADMIN', 'DELETE', 'ENTER'));

ALTER TABLE platform_environments ADD COLUMN entry_link BYTEA;
ALTER TABLE platform_environments ADD COLUMN entry_expires_at TIMESTAMPTZ;
ALTER TABLE platform_environments ADD COLUMN entry_user_id UUID REFERENCES users(id) ON DELETE SET NULL;

-- DEC-SHARED-MAIL-001: a company without its own mail server sends through the owner's.
ALTER TABLE platform_environments ADD COLUMN shared_mail BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE mail_settings ADD COLUMN provided_version VARCHAR(64);
