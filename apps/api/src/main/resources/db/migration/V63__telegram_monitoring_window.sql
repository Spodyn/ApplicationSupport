ALTER TABLE channels ADD COLUMN monitoring_since TIMESTAMPTZ;

CREATE FUNCTION set_telegram_monitoring_since() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.grouping_strategy IN ('TELEGRAM_TOPIC', 'TELEGRAM_CHAT_ACTIVE_CASE')
        AND NEW.active AND NOT NEW.ignored AND NEW.customer_id IS NOT NULL THEN
        IF TG_OP = 'INSERT' THEN
            NEW.monitoring_since := clock_timestamp();
        ELSIF NOT OLD.active OR OLD.ignored OR OLD.customer_id IS DISTINCT FROM NEW.customer_id THEN
            NEW.monitoring_since := clock_timestamp();
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER telegram_monitoring_since
    BEFORE INSERT OR UPDATE OF active, ignored, customer_id ON channels
    FOR EACH ROW EXECUTE FUNCTION set_telegram_monitoring_since();

ALTER TABLE integrations ADD COLUMN telegram_enabled_since TIMESTAMPTZ;

CREATE FUNCTION set_telegram_enabled_since() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.telegram_enabled_since := clock_timestamp();
    RETURN NEW;
END;
$$;

CREATE TRIGGER telegram_enabled_since
    BEFORE UPDATE OF status ON integrations
    FOR EACH ROW
    WHEN (NEW.provider = 'TELEGRAM' AND NEW.status = 'ENABLED' AND OLD.status <> NEW.status)
    EXECUTE FUNCTION set_telegram_enabled_since();
