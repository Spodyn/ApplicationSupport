package com.unifiedsupportinbox.channel.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.channel.TeamsConversationConfiguration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TeamsConversationConfigurationService implements TeamsConversationConfiguration {
    private final JdbcTemplate jdbc;
    private final AuditEventStore audit;
    TeamsConversationConfigurationService(JdbcTemplate jdbc, AuditEventStore audit) { this.jdbc=jdbc; this.audit=audit; }
    record ChannelSetting(@jakarta.validation.constraints.NotNull UUID channelId, @jakarta.validation.constraints.NotNull Selection selection, @jakarta.validation.constraints.NotNull Mode effectiveMode) {}
    record Setting(@jakarta.validation.constraints.NotNull UUID integrationId, @jakarta.validation.constraints.NotNull Mode defaultMode, long revision, @jakarta.validation.constraints.NotNull List<ChannelSetting> channels) {}

    @Transactional(readOnly=true)
    List<Setting> list(Authentication actor) {
        authorize(actor);
        return jdbc.query("SELECT id FROM integrations WHERE provider='TEAMS' ORDER BY id",(rs,n)->rs.getObject(1,UUID.class))
                .stream().map(this::read).toList();
    }
    private Setting read(UUID integration) {
        var base=jdbc.query("""
                SELECT COALESCE(config_json->>'teamsConversationMode','THREAD_BASED'),
                       COALESCE((config_json->>'teamsConversationRevision')::bigint,0)
                FROM integrations WHERE id=? AND provider='TEAMS'
                """,(rs,n)->new Setting(integration,Mode.valueOf(rs.getString(1)),rs.getLong(2),List.of()),integration)
                .stream().findFirst().orElseThrow(()->ApiProblemException.notFound("Teams integration was not found."));
        var channels=jdbc.query("""
                SELECT id, COALESCE(metadata_json->>'teamsConversationMode','INHERIT') FROM channels
                WHERE integration_id=? AND metadata_json->>'teamsContextType'='standardChannel' ORDER BY id
                """,(rs,n)->{var selection=Selection.valueOf(rs.getString(2)); return new ChannelSetting(rs.getObject(1,UUID.class),selection,
                    selection==Selection.INHERIT?base.defaultMode():Mode.valueOf(selection.name()));},integration);
        return new Setting(integration,base.defaultMode(),base.revision(),channels);
    }
    @Override @Transactional
    public Mode lockRouting(UUID integration, UUID channel) {
        // Same order for intake and admin changes. SHARE permits independent channel intake.
        jdbc.query("SELECT id FROM integrations WHERE id=? FOR SHARE",rs->{},integration);
        return jdbc.query("""
                SELECT CASE WHEN c.metadata_json->>'teamsContextType'='standardChannel'
                  THEN COALESCE(c.metadata_json->>'teamsConversationMode',i.config_json->>'teamsConversationMode','THREAD_BASED')
                  ELSE 'THREAD_BASED' END
                FROM channels c JOIN integrations i ON i.id=c.integration_id
                WHERE c.id=? AND i.id=? AND i.provider='TEAMS' FOR UPDATE OF c
                """,(rs,n)->Mode.valueOf(rs.getString(1)),channel,integration).stream().findFirst()
                .orElseThrow(()->ApiProblemException.notFound("Teams channel was not found."));
    }
    @Transactional
    Setting setDefault(Authentication actor, UUID integration, Mode mode, long revision) {
        authorize(actor); Objects.requireNonNull(mode);
        lockIntegration(integration); var before=read(integration); checkRevision(before,revision);
        if(before.defaultMode()==mode)return before;
        for(var channel:before.channels()) if(channel.selection()==Selection.INHERIT) prepareChannel(channel.channelId(),mode);
        jdbc.update("""
                UPDATE integrations SET config_json=jsonb_set(config_json,'{teamsConversationMode}',to_jsonb(?::text)),updated_at=CURRENT_TIMESTAMP WHERE id=?
                """,mode.name(),integration);
        changed(actor,integration,null,before.defaultMode().name(),mode.name());
        return read(integration);
    }
    @Transactional
    Setting setChannel(Authentication actor, UUID channelId, Selection selection, long revision) {
        authorize(actor); Objects.requireNonNull(selection);
        UUID integration=jdbc.query("SELECT integration_id FROM channels WHERE id=?",(rs,n)->rs.getObject(1,UUID.class),channelId)
                .stream().findFirst().orElseThrow(()->ApiProblemException.notFound("Teams channel was not found."));
        lockIntegration(integration); var before=read(integration); checkRevision(before,revision);
        var channel=before.channels().stream().filter(c->c.channelId().equals(channelId)).findFirst()
                .orElseThrow(()->ApiProblemException.validationFailed("Conversation mode is available only for standard Teams channels."));
        if(channel.selection()==selection)return before;
        Mode effective=selection==Selection.INHERIT?before.defaultMode():Mode.valueOf(selection.name());
        if(effective!=channel.effectiveMode())prepareChannel(channelId,effective);
        if(selection==Selection.INHERIT)jdbc.update("UPDATE channels SET metadata_json=metadata_json-'teamsConversationMode' WHERE id=?",channelId);
        else jdbc.update("UPDATE channels SET metadata_json=jsonb_set(metadata_json,'{teamsConversationMode}',to_jsonb(?::text)) WHERE id=?",selection.name(),channelId);
        changed(actor,integration,channelId,channel.selection().name(),selection.name()); return read(integration);
    }
    private void lockIntegration(UUID integration) {
        if(jdbc.query("SELECT id FROM integrations WHERE id=? AND provider='TEAMS' FOR UPDATE",(rs,n)->rs.getObject(1,UUID.class),integration).isEmpty())
            throw ApiProblemException.notFound("Teams integration was not found.");
    }
    private void prepareChannel(UUID channel, Mode mode) {
        jdbc.query("SELECT id FROM channels WHERE id=? FOR UPDATE",rs->{},channel);
        var active=jdbc.query("SELECT id,external_thread_key FROM cases WHERE channel_id=? AND status NOT IN ('RESOLVED','IGNORED') ORDER BY id FOR UPDATE",
                (rs,n)->new Active(rs.getObject(1,UUID.class),rs.getString(2)),channel);
        if(mode==Mode.CHANNEL_BASED && active.size()>1)
            throw ApiProblemException.teamsConversationModeConflict(com.unifiedsupportinbox.ApiProblemCode.TEAMS_CONVERSATION_MODE_AMBIGUOUS,"Resolve the channel's multiple active Cases before changing mode (AMBIGUOUS).");
        if(mode==Mode.THREAD_BASED && active.stream().anyMatch(c->c.thread()==null))
            throw ApiProblemException.teamsConversationModeConflict(com.unifiedsupportinbox.ApiProblemCode.TEAMS_CONVERSATION_MODE_ACTIVE_CHANNEL_CASE,"Resolve the active channel Case before switching to threads (ACTIVE_CHANNEL_CASE).");
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM messages m JOIN cases c ON c.id=m.case_id
                  WHERE c.channel_id=? AND c.status NOT IN ('RESOLVED','IGNORED') AND NOT m.inbound AND m.delivery_status IN ('QUEUED','SENDING','FAILED'))
                """,Boolean.class,channel)))
            throw ApiProblemException.teamsConversationModeConflict(com.unifiedsupportinbox.ApiProblemCode.TEAMS_CONVERSATION_MODE_DELIVERY_PENDING,"Complete pending deliveries before changing mode.");
        jdbc.update("UPDATE cases SET teams_conversation_mode=? WHERE channel_id=? AND status NOT IN ('RESOLVED','IGNORED')",mode.name(),channel);
    }
    private void changed(Authentication actor,UUID integration,UUID channel,String before,String after) {
        jdbc.update("UPDATE integrations SET config_json=jsonb_set(config_json,'{teamsConversationRevision}',to_jsonb(COALESCE((config_json->>'teamsConversationRevision')::bigint,0)+1)) WHERE id=?",integration);
        Map<String,Object> metadata=new LinkedHashMap<>();metadata.put("before",before);metadata.put("after",after);metadata.put("integrationId",integration);
        if(channel!=null)metadata.put("channelId",channel);
        audit.append(AuditActors.type(actor),AuditActors.userId(actor),"TEAMS_CONVERSATION_MODE_UPDATED",channel==null?"INTEGRATION":"CHANNEL",channel==null?integration:channel,null,metadata);
    }
    private static void checkRevision(Setting before,long revision){if(before.revision()!=revision)throw ApiProblemException.conflict("Conversation settings changed. Refresh and try again.");}
    private static void authorize(Authentication actor){if(actor==null||!actor.isAuthenticated()||actor.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("manage_integrations")))throw ApiProblemException.accessDenied();}
    private record Active(UUID id,String thread) {}
}
