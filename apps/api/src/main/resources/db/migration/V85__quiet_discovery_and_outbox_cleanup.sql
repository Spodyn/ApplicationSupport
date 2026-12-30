-- Periodic discovery moves leases and timestamps every 30 seconds. Those are not a change of settings, so they no longer
-- wake every open application; the settings page polls the discovery state itself.
CREATE OR REPLACE TRIGGER application_settings AFTER INSERT OR DELETE ON integration_connection_settings
FOR EACH ROW EXECUTE FUNCTION application_realtime_hint('settings');
CREATE TRIGGER application_settings_changed AFTER UPDATE ON integration_connection_settings
FOR EACH ROW WHEN (
    to_jsonb(NEW) - ARRAY['lease_token', 'lease_until', 'next_discovery_at', 'last_discovered_at',
                          'retry_not_before', 'discovery_requested', 'discovery_state']
    IS DISTINCT FROM
    to_jsonb(OLD) - ARRAY['lease_token', 'lease_until', 'next_discovery_at', 'last_discovered_at',
                          'retry_not_before', 'discovery_requested', 'discovery_state'])
EXECUTE FUNCTION application_realtime_hint('settings');

-- Delivered events are removed after 7 days (OutboxCleanup).
CREATE INDEX ix_outbox_events_published ON outbox_events (published_at) WHERE status = 'PUBLISHED';
