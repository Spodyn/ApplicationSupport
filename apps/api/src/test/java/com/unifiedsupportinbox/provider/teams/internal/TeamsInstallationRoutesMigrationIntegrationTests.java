package com.unifiedsupportinbox.provider.teams.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Tag("integration")
class TeamsInstallationRoutesMigrationIntegrationTests {
    private static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES=TestInfrastructure.postgres();
    private final ObjectMapper json=new ObjectMapper();
    private JdbcTemplate jdbc;
    private UUID integration;
    private UUID team;

    @BeforeAll static void start(){POSTGRES.start();}
    @AfterAll static void stop(){POSTGRES.stop();}
    private org.flywaydb.core.api.configuration.FluentConfiguration flyway(){
        return Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
    }
    @BeforeEach void previousRevision(){
        flyway().cleanDisabled(false).load().clean();
        flyway().target("59").load().migrate();
        jdbc=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));
        integration=jdbc.queryForObject("INSERT INTO integrations(provider,display_name,status,health,workspace_external_id) VALUES ('TEAMS','Retained Teams','ENABLED','HEALTHY','tenant') RETURNING id",UUID.class);
        team=UUID.randomUUID();
        jdbc.update("INSERT INTO teams_instance_binding(integration_id,team_id,bot_team_id) VALUES (?,?,'selected-bot-team')",integration,team);
    }

    @Test void upgradeBackfillsOnlyTheSelectedAuthenticatedTeamAndPreservesRemovalAndRetention(){
        ObjectNode added=activity("2026-11-19T12:00:00Z");added.put("type","installationUpdate").put("action","add");save(added);
        ObjectNode removed=activity("2026-11-19T12:00:02Z");removed.put("type","conversationUpdate");
        removed.putArray("membersRemoved").addObject().put("id","client");UUID removal=save(removed);
        ObjectNode sameTime=activity("2026-11-19T12:00:02Z");sameTime.put("type","installationUpdate").put("action","add-upgrade");save(sameTime);
        ObjectNode foreign=activity("2026-11-19T12:00:10Z");
        ((ObjectNode)foreign.path("channelData").path("team")).put("aadGroupId",UUID.randomUUID().toString()).put("id","selected-bot-team");save(foreign);
        ObjectNode unsafe=activity("2026-11-19T12:00:11Z");unsafe.put("serviceUrl","https://attacker.example/teams/");save(unsafe);
        ObjectNode malformed=activity("not-a-timestamp");save(malformed);
        ObjectNode group=activity("2026-11-19T12:00:12Z");((ObjectNode)group.path("conversation")).put("conversationType","groupChat");save(group);
        ObjectNode wrongTenant=activity("2026-11-19T12:00:13Z");((ObjectNode)wrongTenant.path("channelData").path("tenant")).put("id","another-tenant");save(wrongTenant);

        var current=flyway().load();current.migrate();current.validate();
        assertThat(current.info().pending()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_installation_routes",Integer.class)).isOne();
        var route=jdbc.queryForMap("SELECT active,source_event_id,service_url FROM teams_installation_routes");
        assertThat(route).containsEntry("active",false).containsEntry("source_event_id",removal)
                .containsEntry("service_url","https://smba.trafficmanager.net/emea/");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events",Integer.class)).isEqualTo(8);
        jdbc.update("DELETE FROM inbound_events WHERE id=?",removal);
        assertThat(jdbc.queryForObject("SELECT source_event_id IS NULL AND NOT active FROM teams_installation_routes",Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages",Integer.class)).isZero();
    }

    @Test void upgradeAcceptsPreviouslyVerifiedBotTeamIdentityAndLeavesLegacyChannelRoutesUntouched(){
        ObjectNode known=activity("2026-11-19T12:00:00Z");
        ((ObjectNode)known.path("channelData").path("team")).remove("aadGroupId");
        ((ObjectNode)known.path("channelData").path("team")).put("id","selected-bot-team");save(known);
        jdbc.update("INSERT INTO teams_conversation_routes(integration_id,external_channel_id,thread_key,connector_conversation_id,service_url,bot_id,context_type) VALUES (?,'legacy-channel','thread','legacy-channel;messageid=thread','https://smba.trafficmanager.net/emea/','28:client','standardChannel')",integration);
        var current=flyway().load();current.migrate();current.validate();
        assertThat(jdbc.queryForObject("SELECT active FROM teams_installation_routes",Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT connector_conversation_id FROM teams_conversation_routes",String.class)).isEqualTo("legacy-channel;messageid=thread");
    }

    private ObjectNode activity(String timestamp){
        ObjectNode a=json.createObjectNode().put("type","message").put("channelId","msteams").put("timestamp",timestamp)
                .put("serviceUrl","https://smba.trafficmanager.net/emea/");
        a.putObject("recipient").put("id","28:client");
        a.putObject("conversation").put("conversationType","channel");
        var data=a.putObject("channelData");data.putObject("team").put("aadGroupId",team.toString());data.putObject("tenant").put("id","tenant");
        return a;
    }
    private UUID save(ObjectNode activity){
        return jdbc.queryForObject("INSERT INTO inbound_events(provider,integration_id,external_event_id,payload_json,status,processed_at,correlation_id) VALUES ('TEAMS',?,?,?::jsonb,'PROCESSED',CURRENT_TIMESTAMP,'migration-test') RETURNING id",
                UUID.class,integration,UUID.randomUUID().toString(),json.writeValueAsString(activity));
    }
}
