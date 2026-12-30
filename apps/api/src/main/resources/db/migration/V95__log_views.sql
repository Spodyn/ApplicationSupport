-- DEC-LOG-VIEWS-001: what happened at work (App Logs) next to the permanent change history (audit_events).
-- Rows are deleted after 100 days. Message text, passwords and keys never belong here.
CREATE TABLE app_log_events (
    id uuid NOT NULL DEFAULT uuidv7(),
    occurred_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actor_type varchar(16) NOT NULL,
    actor_user_id uuid,
    actor_reference varchar(320),
    action varchar(128) NOT NULL,
    entity_type varchar(64) NOT NULL,
    entity_id uuid,
    case_id uuid,
    outcome varchar(8) NOT NULL,
    error_code varchar(128),
    http_status integer,
    correlation_id varchar(128),
    metadata_json jsonb NOT NULL DEFAULT '{}'::jsonb,

    CONSTRAINT pk_app_log_events PRIMARY KEY (id),
    CONSTRAINT fk_app_log_events_actor FOREIGN KEY (actor_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT fk_app_log_events_case FOREIGN KEY (case_id) REFERENCES cases(id) ON DELETE SET NULL,
    CONSTRAINT ck_app_log_events_actor_type CHECK (actor_type IN ('USER', 'ADMIN', 'SYSTEM', 'PROVIDER')),
    CONSTRAINT ck_app_log_events_outcome CHECK (outcome IN ('OK', 'ERROR')),
    CONSTRAINT ck_app_log_events_metadata CHECK (jsonb_typeof(metadata_json) = 'object')
);
CREATE INDEX idx_app_log_events_occurred ON app_log_events (occurred_at DESC, id DESC);
CREATE INDEX idx_app_log_events_actor ON app_log_events (actor_user_id) WHERE actor_user_id IS NOT NULL;
CREATE INDEX idx_app_log_events_case ON app_log_events (case_id) WHERE case_id IS NOT NULL;

-- The settings history stays quick to read however many Case events there are.
CREATE INDEX idx_audit_events_changes ON audit_events (occurred_at DESC, id DESC) WHERE case_id IS NULL;
