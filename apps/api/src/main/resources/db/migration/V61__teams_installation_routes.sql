-- Authenticated team-level service references. No channel/thread identity is copied
-- between channels; history supplies the exact Graph channel and message identity.
CREATE TABLE teams_installation_routes (
    integration_id uuid NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
    team_id uuid NOT NULL,
    service_url varchar(2048) NOT NULL,
    bot_id varchar(255) NOT NULL,
    active boolean NOT NULL,
    activity_at timestamptz NOT NULL,
    source_event_id uuid REFERENCES inbound_events(id) ON DELETE SET NULL,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (integration_id, team_id)
);

-- Existing raw activities reached this table only through authenticated intake.
-- Recover an unambiguous selected-team reference; never borrow another team's
-- route or infer a service URL from Graph, a channel name or a global endpoint.
WITH trusted AS (
    SELECT e.id, e.integration_id, b.team_id,
           e.payload_json->>'serviceUrl' AS service_url,
           e.payload_json #>> '{recipient,id}' AS bot_id,
           CASE WHEN pg_input_is_valid(e.payload_json->>'timestamp','timestamptz')
                THEN (e.payload_json->>'timestamp')::timestamptz END AS activity_at,
           e.payload_json AS activity
    FROM inbound_events e
    JOIN integrations i ON i.id=e.integration_id AND i.provider='TEAMS'
    JOIN teams_instance_binding b ON b.integration_id=e.integration_id
    WHERE e.provider='TEAMS'
      AND e.payload_json->>'channelId'='msteams'
      AND e.payload_json #>> '{channelData,tenant,id}'=i.workspace_external_id
      AND e.payload_json #>> '{conversation,conversationType}'='channel'
      AND (lower(e.payload_json #>> '{channelData,team,aadGroupId}')=b.team_id::text
           OR (COALESCE(e.payload_json #>> '{channelData,team,aadGroupId}','')=''
               AND b.bot_team_id IS NOT NULL AND e.payload_json #>> '{channelData,team,id}'=b.bot_team_id))
      AND e.payload_json->>'serviceUrl' ~ '^https://(smba[.]trafficmanager[.]net|smba[.]infra[.]teams[.]microsoft[.]com)/[A-Za-z0-9/-]*$'
      AND length(e.payload_json #>> '{recipient,id}') BETWEEN 1 AND 255
      AND pg_input_is_valid(e.payload_json->>'timestamp','timestamptz')
      AND e.payload_json->>'type' IN ('message','messageUpdate','messageDelete','installationUpdate','conversationUpdate')
), candidates AS (
    SELECT trusted.*, CASE
        WHEN activity->>'type' IN ('message','messageUpdate','messageDelete') THEN TRUE
        WHEN activity->>'type'='installationUpdate' AND activity->>'action' IN ('add','add-upgrade') THEN TRUE
        WHEN activity->>'type'='installationUpdate' AND activity->>'action' IN ('remove','remove-upgrade') THEN FALSE
        WHEN activity->>'type'='conversationUpdate' AND (
            activity->'membersRemoved' @> jsonb_build_array(jsonb_build_object('id',bot_id)) OR
            activity->'membersRemoved' @> jsonb_build_array(jsonb_build_object('id',regexp_replace(bot_id,'^28:',''))) OR
            activity->'membersRemoved' @> jsonb_build_array(jsonb_build_object('id','28:'||regexp_replace(bot_id,'^28:','')))) THEN FALSE
        WHEN activity->>'type'='conversationUpdate' AND (
            activity->'membersAdded' @> jsonb_build_array(jsonb_build_object('id',bot_id)) OR
            activity->'membersAdded' @> jsonb_build_array(jsonb_build_object('id',regexp_replace(bot_id,'^28:',''))) OR
            activity->'membersAdded' @> jsonb_build_array(jsonb_build_object('id','28:'||regexp_replace(bot_id,'^28:','')))) THEN TRUE
        ELSE NULL END AS active
    FROM trusted
), latest AS (
    SELECT DISTINCT ON (integration_id, team_id) * FROM candidates WHERE active IS NOT NULL
    ORDER BY integration_id, team_id, activity_at DESC, active ASC, id DESC
)
INSERT INTO teams_installation_routes(integration_id,team_id,service_url,bot_id,active,activity_at,source_event_id)
SELECT integration_id,team_id,service_url,bot_id,active,activity_at,id FROM latest;
