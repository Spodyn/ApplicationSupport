-- DEC-ONBOARDING-WIZARD-001: credentials obtained through a provider's own install flow (Slack OAuth)
-- are stored AES-GCM encrypted with the server instance key. Plaintext never reaches the database,
-- the browser or logs. A reference starting with "installed/" resolves here before the secret directory.
CREATE TABLE provider_installed_secrets (
    secret_ref      VARCHAR(512) NOT NULL,
    credential_key  VARCHAR(128) NOT NULL,
    ciphertext      BYTEA        NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_provider_installed_secrets PRIMARY KEY (secret_ref, credential_key),
    CONSTRAINT ck_provider_installed_secrets_ref CHECK (secret_ref LIKE 'installed/%')
);
