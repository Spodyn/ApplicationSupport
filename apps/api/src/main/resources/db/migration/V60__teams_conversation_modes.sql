-- Additive expansion: existing installations stay thread based. Never merge history.
ALTER TABLE cases ADD COLUMN teams_conversation_mode varchar(16)
    CHECK (teams_conversation_mode IN ('THREAD_BASED','CHANNEL_BASED'));
CREATE UNIQUE INDEX uq_teams_channel_active_case ON cases(integration_id,channel_id)
    WHERE provider='TEAMS' AND teams_conversation_mode='CHANNEL_BASED' AND status NOT IN ('RESOLVED','IGNORED');
ALTER TABLE integrations ADD CONSTRAINT chk_teams_conversation_mode
    CHECK (NOT config_json ? 'teamsConversationMode' OR
       (provider='TEAMS' AND config_json->>'teamsConversationMode' IN ('THREAD_BASED','CHANNEL_BASED')));
ALTER TABLE channels ADD CONSTRAINT chk_teams_channel_conversation_mode
    CHECK (NOT metadata_json ? 'teamsConversationMode' OR metadata_json->>'teamsConversationMode' IN ('THREAD_BASED','CHANNEL_BASED'));
