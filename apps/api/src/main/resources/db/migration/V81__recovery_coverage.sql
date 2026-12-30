-- Automatic recovery catches up from each channel's last fully processed range.
-- Expand-only: the previous application version ignores every new column.
ALTER TABLE integration_resync_tasks ADD COLUMN task_from_at TIMESTAMPTZ;
ALTER TABLE integration_resync_settings ADD COLUMN checkpoint_reset_at TIMESTAMPTZ;
ALTER TABLE channels ADD COLUMN recovery_floor_at TIMESTAMPTZ;
ALTER TABLE channels ADD COLUMN recovery_paused BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_inbound_events_resync_task ON inbound_events(resync_task_id) WHERE resync_task_id IS NOT NULL;
CREATE INDEX idx_integration_resync_channel ON integration_resync_tasks(channel_id) WHERE thread_key = '';

-- Automatic recovery must not reach back into a period when a channel was deliberately unmonitored.
CREATE FUNCTION set_channel_recovery_floor() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NOT OLD.active OR OLD.ignored) AND NEW.active AND NOT NEW.ignored THEN
        NEW.recovery_floor_at := clock_timestamp();
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER channel_recovery_floor
    BEFORE UPDATE OF active, ignored ON channels
    FOR EACH ROW EXECUTE FUNCTION set_channel_recovery_floor();

-- A disabled integration may pass through CONFIGURING before it is enabled again.
CREATE FUNCTION set_integration_recovery_floor() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status = 'DISABLED' THEN
        UPDATE channels SET recovery_paused = TRUE WHERE integration_id = NEW.id;
    ELSIF NEW.status = 'ENABLED' THEN
        UPDATE channels SET recovery_paused = FALSE, recovery_floor_at = clock_timestamp()
        WHERE integration_id = NEW.id AND recovery_paused;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER integration_recovery_floor
    AFTER UPDATE OF status ON integrations
    FOR EACH ROW EXECUTE FUNCTION set_integration_recovery_floor();

-- Integrations that are already disabled are in a deliberate gap too.
UPDATE channels c SET recovery_paused = TRUE FROM integrations i
WHERE i.id = c.integration_id AND i.status = 'DISABLED';
