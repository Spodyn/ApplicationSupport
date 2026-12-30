-- DEC-COMPANY-DELETION-001: a removed company stays restorable; its data disappears at delete_at, or earlier after a
-- confirmation. Only a protected form of the e-mailed code is stored.
ALTER TABLE platform_environments
    ADD COLUMN delete_at TIMESTAMPTZ,
    ADD COLUMN deletion_code BYTEA,
    ADD COLUMN deletion_code_expires_at TIMESTAMPTZ,
    ADD COLUMN deletion_code_attempts INTEGER NOT NULL DEFAULT 0;

-- Companies hidden before this rule existed get the whole period from now.
UPDATE platform_environments SET archived_at = CURRENT_TIMESTAMP, delete_at = CURRENT_TIMESTAMP + INTERVAL '30 days'
WHERE archived_at IS NOT NULL;
ALTER TABLE platform_environments ADD CONSTRAINT ck_platform_environments_archive
    CHECK ((archived_at IS NULL) = (delete_at IS NULL));

ALTER TABLE platform_jobs DROP CONSTRAINT platform_jobs_kind_check;
ALTER TABLE platform_jobs ADD CONSTRAINT platform_jobs_kind_check
    CHECK (kind IN ('CREATE', 'START', 'STOP', 'UPDATE', 'ROLLBACK', 'BACKUP', 'INVITE_ADMIN', 'DELETE'));
