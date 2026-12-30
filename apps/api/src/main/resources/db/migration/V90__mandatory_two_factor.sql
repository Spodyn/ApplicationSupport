-- DEC-MANDATORY-TWO-FACTOR-001: administrators may require two-factor sign-in for themselves or for everyone.
ALTER TABLE organization_settings
    ADD COLUMN two_factor_policy VARCHAR(16) NOT NULL DEFAULT 'OFF',
    ADD CONSTRAINT ck_organization_settings_two_factor_policy CHECK (two_factor_policy IN ('OFF', 'ADMINS', 'EVERYONE'));

-- Recovery codes are no longer accepted. The empty table stays for the previous application version; drop it in a later release.
DELETE FROM user_recovery_codes;
