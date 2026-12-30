-- DEC-MANY-CONNECTIONS-001: every Slack and Teams connection has its own sender and its own support account.
-- integration_sender_modes keeps only the choice proposed for the next connection of a provider.
CREATE TABLE integration_senders (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    mode VARCHAR(32) NOT NULL DEFAULT 'BOT' CHECK (mode IN ('BOT', 'SUPPORT_ACCOUNT')),
    planned_mode VARCHAR(32) CHECK (planned_mode IN ('BOT', 'SUPPORT_ACCOUNT')),
    version BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- The version is copied, so replies already queued with it are still delivered.
INSERT INTO integration_senders (integration_id, mode, planned_mode, version)
SELECT i.id, m.mode, m.planned_mode, m.version
FROM integrations i JOIN integration_sender_modes m ON m.provider = i.provider;

CREATE FUNCTION initialize_integration_sender() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO integration_senders (integration_id, planned_mode)
    SELECT NEW.id, NULLIF(COALESCE(m.planned_mode, m.mode), 'BOT')
    FROM integration_sender_modes m WHERE m.provider = NEW.provider;
    RETURN NEW;
END;
$$;
CREATE TRIGGER initialize_integration_sender_trigger AFTER INSERT ON integrations
    FOR EACH ROW EXECUTE FUNCTION initialize_integration_sender();

-- Same ciphertext under a reference of the connection; the shared row stays readable for the previous release.
INSERT INTO provider_installed_secrets (secret_ref, credential_key, ciphertext, updated_at)
SELECT 'installed/support-account/' || i.id, s.credential_key, s.ciphertext, s.updated_at
FROM provider_installed_secrets s
JOIN integrations i ON s.secret_ref = 'installed/support-account/' || lower(i.provider)
WHERE i.status <> 'DISABLED' AND i.provider IN ('SLACK', 'TEAMS');

-- Several Teams connections: one team each, in the same or in different Microsoft organisations.
ALTER TABLE teams_instance_binding DROP CONSTRAINT teams_instance_binding_pkey;
-- The column stays, unused and empty for new rows, so the version still running during an update keeps working.
ALTER TABLE teams_instance_binding ALTER COLUMN singleton DROP NOT NULL;
ALTER TABLE teams_instance_binding ALTER COLUMN singleton DROP DEFAULT;
ALTER TABLE teams_instance_binding ADD PRIMARY KEY (integration_id);
CREATE INDEX idx_teams_instance_binding_team ON teams_instance_binding (team_id);

DROP INDEX uq_integrations_active_provider_workspace;
CREATE UNIQUE INDEX uq_integrations_active_provider_workspace
    ON integrations (provider, workspace_external_id)
    WHERE workspace_external_id IS NOT NULL
      AND status <> 'DISABLED'
      AND provider <> 'TEAMS';

-- A connection may use its own Microsoft application; without a row it uses the application of this server.
-- The client secret is stored encrypted in provider_installed_secrets.
CREATE TABLE teams_applications (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    client_id UUID NOT NULL,
    tenant_id UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
