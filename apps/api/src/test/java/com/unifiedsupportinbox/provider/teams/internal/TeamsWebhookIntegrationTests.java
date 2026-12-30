package com.unifiedsupportinbox.provider.teams.internal;

import static org.assertj.core.api.Assertions.*;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.*;
import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

@Tag("integration")
class TeamsWebhookIntegrationTests {
    static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES=TestInfrastructure.postgres();
    static ConfigurableApplicationContext context;
    static JdbcTemplate jdbc;
    static URI endpoint;
    static final HttpClient HTTP=HttpClient.newHttpClient();
    static final String CLIENT=TeamsSecurityTests.CLIENT, TENANT=TeamsSecurityTests.TENANT, TEAM="11111111-1111-4111-8111-111111111111";
    @BeforeAll static void start() {
        POSTGRES.start();
        context=new SpringApplicationBuilder(UsiApiApplication.class,SyntheticKeys.class).profiles("test")
                .run("--server.port=0","--server.address=127.0.0.1","--spring.datasource.url="+POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username="+POSTGRES.getUsername(),"--spring.datasource.password="+POSTGRES.getPassword(),
                        "--spring.datasource.driver-class-name="+POSTGRES.getDriverClassName(),"--spring.flyway.enabled=true","--spring.jpa.hibernate.ddl-auto=validate");
        jdbc=context.getBean(JdbcTemplate.class);
        endpoint=URI.create("http://127.0.0.1:"+context.getEnvironment().getProperty("local.server.port")+"/api/v1/provider-callbacks/teams");
    }
    @AfterAll static void stop() {if(context!=null) context.close();POSTGRES.stop();}
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class SyntheticKeys {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        TeamsApplications syntheticApplications(JdbcTemplate database) {return new TeamsApplications(database,CLIENT,TENANT);}
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        TeamsJwtAuthenticator syntheticAuthenticator(TeamsApplications applications) {
            return new TeamsJwtAuthenticator(applications,()->new TeamsJwtAuthenticator.SigningKeys(
                    new JWKSet(TeamsSecurityTests.KEY.toPublicJWK()),Map.of()),Clock.systemUTC());
        }
    }
    @BeforeEach void fixture() {
        TestInfrastructure.resetPostgres(POSTGRES);
        jdbc.update("INSERT INTO integrations(provider,display_name,status,health,workspace_external_id,secret_ref) VALUES ('TEAMS','Synthetic Teams','ENABLED','UNKNOWN',?,'synthetic/teams')",TENANT);
        jdbc.update("INSERT INTO teams_instance_binding(integration_id,team_id) SELECT id,?::uuid FROM integrations WHERE provider='TEAMS'",TEAM);
    }
    String payload(String id,String type,String conversation) {
        return "{\"id\":\""+id+"\",\"type\":\""+type+"\",\"channelId\":\"msteams\",\"timestamp\":\"2026-11-19T12:00:00Z\",\"serviceUrl\":\"https://smba.trafficmanager.net/emea/\",\"recipient\":{\"id\":\"28:"+CLIENT+"\"},\"channelData\":{\"team\":{\"aadGroupId\":\""+TEAM+"\"},\"tenant\":{\"id\":\""+TENANT+"\"}},\"conversation\":{\"id\":\""+conversation+"\"}}";
    }
    String token() throws Exception {return token(CLIENT);}
    String token(String audience) throws Exception {
        var jwt=new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(TeamsSecurityTests.KEY.getKeyID()).build(),
                new JWTClaimsSet.Builder().issuer("https://api.botframework.com").audience(audience)
                        .expirationTime(Date.from(Instant.now().plusSeconds(300))).notBeforeTime(Date.from(Instant.now().minusSeconds(60)))
                        .claim("serviceurl","https://smba.trafficmanager.net/emea/").build());
        jwt.sign(new RSASSASigner(TeamsSecurityTests.KEY));return "Bearer "+jwt.serialize();
    }
    HttpResponse<String> post(String body,String token) throws Exception {
        var request=HttpRequest.newBuilder(endpoint).header("Content-Type","application/json");
        if(token!=null) request.header("Authorization",token);
        return HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    @Test void severalTeamsAndOrganisationsShareOneAddressAndEveryEventReachesItsOwnConnection() throws Exception {
        String otherTeam=UUID.randomUUID().toString(),otherTenant=UUID.randomUUID().toString(),otherClient=UUID.randomUUID().toString();
        UUID first=jdbc.queryForObject("SELECT integration_id FROM teams_instance_binding",UUID.class);
        UUID second=connection(TENANT,otherTeam),third=connection(otherTenant,TEAM);
        jdbc.update("INSERT INTO teams_applications(integration_id,client_id,tenant_id) VALUES (?,?::uuid,?::uuid)",third,otherClient,otherTenant);
        assertThat(post(payload("1","message","chat-1"),token()).statusCode()).isEqualTo(200);
        assertThat(post(payload("2","message","chat-2").replace("aadGroupId\":\""+TEAM,"aadGroupId\":\""+otherTeam),token()).statusCode()).isEqualTo(200);
        String foreign=payload("3","message","chat-3").replace(TENANT,otherTenant).replace("28:"+CLIENT,"28:"+otherClient);
        // The bot of this server may not speak for the other organisation.
        assertThat(post(foreign,token()).statusCode()).isEqualTo(401);
        assertThat(post(payload("3","message","chat-3").replace(TENANT,otherTenant),token()).statusCode()).isEqualTo(401);
        assertThat(post(foreign,token(otherClient)).statusCode()).isEqualTo(200);
        assertThat(post(payload("4","message","chat-4").replace("aadGroupId\":\""+TEAM,"aadGroupId\":\""+UUID.randomUUID()),token()).statusCode()).isEqualTo(401);
        for(UUID connection:java.util.List.of(first,second,third))
            assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events WHERE integration_id=?",Integer.class,connection)).isEqualTo(1);
    }
    UUID connection(String tenant,String team) {
        UUID id=jdbc.queryForObject("INSERT INTO integrations(provider,display_name,status,health,workspace_external_id,secret_ref) VALUES ('TEAMS','Another Teams','ENABLED','UNKNOWN',?,'synthetic/teams') RETURNING id",UUID.class,tenant);
        jdbc.update("INSERT INTO teams_instance_binding(integration_id,team_id) VALUES (?,?::uuid)",id,team);
        return id;
    }
    @Test void signedIntakeDeduplicatesRetriesButNotOtherConversationsOrEdits() throws Exception {
        String body=payload("1","message","chat-1");
        assertThat(post(body,token()).statusCode()).isEqualTo(200);
        assertThat(post(body,token()).statusCode()).isEqualTo(200);
        assertThat(post(payload("1","message","chat-2"),token()).statusCode()).isEqualTo(200);
        assertThat(post(payload("1","messageUpdate","chat-1"),token()).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events",Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type='teams.inbound.received'",Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events WHERE correlation_id IS NOT NULL AND status='RECEIVED'",Integer.class)).isEqualTo(3);
    }
    @Test void anonymousForgedWrongTenantAndMalformedBodiesCannotCreateDurableEvents() throws Exception {
        String body=payload("1","message","chat-1");
        assertThat(post(body,null).statusCode()).isEqualTo(401);
        assertThat(post(body,"Bearer forged").statusCode()).isEqualTo(401);
        assertThat(post(body.replace(TENANT,"33333333-3333-4333-8333-333333333333"),token()).statusCode()).isEqualTo(401);
        assertThat(post(body.replace(TEAM,"44444444-4444-4444-8444-444444444444"),token()).statusCode()).isEqualTo(401);
        assertThat(post("{",token()).statusCode()).isEqualTo(400);
        assertThat(post(body.replace("\"id\":\"1\",",""),token()).statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_installation_routes",Integer.class)).isZero();
    }
    @Test void selectedTeamChangeBetweenVerificationAndPersistenceCannotStoreAnEvent() {
        UUID integration=jdbc.queryForObject("SELECT integration_id FROM teams_instance_binding",UUID.class);
        jdbc.update("UPDATE teams_instance_binding SET team_id=?::uuid",UUID.randomUUID().toString());
        assertThatThrownBy(()->context.getBean(TeamsInboundDeliveryService.class).persistTeamAndWake(integration,UUID.fromString(TEAM),"stale",payload("stale","message","channel"),"stale"))
                .isInstanceOf(com.unifiedsupportinbox.ApiProblemException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_installation_routes",Integer.class)).isZero();
    }

    @Test void installationCallbackEnablesHistoryInAnotherDiscoveredChannelWithoutAHumanMessage() throws Exception {
        UUID integration=jdbc.queryForObject("SELECT integration_id FROM teams_instance_binding",UUID.class);
        var json=new tools.jackson.databind.ObjectMapper();
        var installed=(tools.jackson.databind.node.ObjectNode)json.readTree(payload("installed","installationUpdate","general-channel"));
        installed.put("action","add");
        ((tools.jackson.databind.node.ObjectNode)installed.path("conversation")).put("conversationType","channel");
        assertThat(post(json.writeValueAsString(installed),token()).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages",Integer.class)).isZero();
        UUID channel=jdbc.queryForObject("""
                INSERT INTO channels(integration_id,external_channel_id,name,grouping_strategy,metadata_json)
                VALUES (?,'support-test','Support test','TEAMS_ROOT_REPLIES',?::jsonb) RETURNING id
                """,UUID.class,integration,"{\"teamsContextType\":\"standardChannel\",\"teamsTeamId\":\""+TEAM+"\"}");
        var task=new com.unifiedsupportinbox.provider.HistoryRecoveryAdapter.Task(UUID.randomUUID(),UUID.randomUUID(),
                integration,channel,"support-test","TEAMS","manual",null,Instant.now(),"",null,UUID.randomUUID(),
                json.readTree("{\"teamsContextType\":\"standardChannel\",\"teamsTeamId\":\""+TEAM+"\"}"));
        var message=json.readTree("""
                {"id":"history-root","createdDateTime":"2026-11-19T12:00:01Z",
                 "from":{"user":{"id":"test-human","displayName":"Test Human"}},
                 "body":{"content":"Recovered before any live channel activity"}}
                """);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_conversation_routes",Integer.class)).isZero();
        UUID recovered=context.getBean(TeamsHistoryRecoveryAdapter.class).enqueue(task,message);
        String body=jdbc.queryForObject("SELECT payload_json::text FROM inbound_events WHERE id=?",String.class,recovered);
        assertThat(json.readTree(body).path("serviceUrl").asText()).isEqualTo("https://smba.trafficmanager.net/emea/");
        assertThat(json.readTree(body).path("channelData").path("channel").path("id").asText()).isEqualTo("support-test");
        assertThat(json.readTree(body).path("conversation").path("id").asText()).isEqualTo("support-test;messageid=history-root");
        assertThat(json.readTree(body).path("recipient").path("id").asText()).isEqualTo("28:"+CLIENT);
        // A fresh repository instance reads the durable reference after a restart;
        // it cannot borrow it for another integration or a changed selected team.
        var restarted=new TeamsInstallationRouteStore(jdbc);
        assertThat(restarted.find(integration,UUID.fromString(TEAM)).active()).isTrue();
        assertThat(restarted.find(UUID.randomUUID(),UUID.fromString(TEAM))).isNull();
        assertThat(context.getBean(TeamsHistoryRecoveryAdapter.class).enqueue(task,message)).isEqualTo(recovered);
        jdbc.update("UPDATE teams_installation_routes SET service_url='https://attacker.example/'");
        assertThatThrownBy(()->context.getBean(TeamsHistoryRecoveryAdapter.class).enqueue(task,message))
                .isInstanceOfSatisfying(com.unifiedsupportinbox.provider.HistoryRecoveryAdapter.Unavailable.class,e->assertThat(e.code).isEqualTo("TEAMS_UNTRUSTED_SERVICE_URL"));
        jdbc.update("UPDATE teams_installation_routes SET service_url='https://smba.trafficmanager.net/emea/'");
        jdbc.update("INSERT INTO teams_conversation_routes(integration_id,external_channel_id,thread_key,connector_conversation_id,service_url,bot_id,context_type) VALUES (?,'support-test','history-root','support-test;messageid=history-root','https://smba.trafficmanager.net/emea/',?,'standardChannel')",integration,"28:"+CLIENT);
        installed.put("id","uninstalled").put("action","remove").put("timestamp","2026-11-19T12:00:03Z");
        assertThat(post(json.writeValueAsString(installed),token()).statusCode()).isEqualTo(200);
        assertThatThrownBy(()->context.getBean(TeamsHistoryRecoveryAdapter.class).enqueue(task,message))
                .isInstanceOfSatisfying(com.unifiedsupportinbox.provider.HistoryRecoveryAdapter.Unavailable.class,e->assertThat(e.code).isEqualTo("TEAMS_BOT_NOT_INSTALLED"));
        jdbc.update("UPDATE teams_instance_binding SET team_id=?::uuid",UUID.randomUUID().toString());
        assertThat(restarted.find(integration,UUID.fromString(TEAM))).isNull();
        assertThatThrownBy(()->context.getBean(TeamsHistoryRecoveryAdapter.class).enqueue(task,message))
                .isInstanceOf(com.unifiedsupportinbox.provider.HistoryRecoveryAdapter.Unavailable.class);
    }

    @Test void removalWinsOverDuplicateOrDelayedInstallationAndOnlyANewerInstallRestoresTheReference() throws Exception {
        UUID integration=jdbc.queryForObject("SELECT integration_id FROM teams_instance_binding",UUID.class);
        var json=new tools.jackson.databind.ObjectMapper();
        var activity=(tools.jackson.databind.node.ObjectNode)json.readTree(payload("install","installationUpdate","general"));
        ((tools.jackson.databind.node.ObjectNode)activity.path("conversation")).put("conversationType","channel");
        activity.put("action","add-upgrade");
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        var routes=new TeamsInstallationRouteStore(jdbc);
        assertThat(routes.find(integration,UUID.fromString(TEAM)).active()).isTrue();
        activity.put("id","remove").put("action","remove-upgrade").put("timestamp","2026-11-19T12:00:02Z");
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        assertThat(routes.find(integration,UUID.fromString(TEAM)).active()).isFalse();
        activity.put("id","delayed-install").put("action","add").put("timestamp","2026-11-19T12:00:01Z");
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        assertThat(routes.find(integration,UUID.fromString(TEAM)).active()).isFalse();
        activity.put("id","same-time-install").put("timestamp","2026-11-19T12:00:02Z");
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        assertThat(routes.find(integration,UUID.fromString(TEAM)).active()).isFalse();
        activity.put("id","reinstalled").put("timestamp","2026-11-19T12:00:03Z");
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        assertThat(routes.find(integration,UUID.fromString(TEAM)).active()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_installation_routes",Integer.class)).isOne();
    }

    @Test void authenticatedReferenceAndInboundWakeRollBackTogether() {
        UUID integration=jdbc.queryForObject("SELECT integration_id FROM teams_instance_binding",UUID.class);
        String activity=payload("rollback","installationUpdate","general").replace("\"type\":\"installationUpdate\"","\"type\":\"installationUpdate\",\"action\":\"add\"")
                .replace("\"conversation\":{\"id\"","\"conversation\":{\"conversationType\":\"channel\",\"id\"");
        new org.springframework.transaction.support.TransactionTemplate(context.getBean(org.springframework.transaction.PlatformTransactionManager.class))
                .executeWithoutResult(tx->{
                    context.getBean(TeamsInboundDeliveryService.class).persistTeamAndWake(integration,UUID.fromString(TEAM),"rollback",activity,"rollback");
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_installation_routes",Integer.class)).isOne();
                    tx.setRollbackOnly();
                });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_installation_routes",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type='teams.inbound.received'",Integer.class)).isZero();
    }

    @Test void conversationMembershipOnlyChangesInstallationForTheBotItself() throws Exception {
        UUID integration=jdbc.queryForObject("SELECT integration_id FROM teams_instance_binding",UUID.class);
        var json=new tools.jackson.databind.ObjectMapper();
        var activity=(tools.jackson.databind.node.ObjectNode)json.readTree(payload("member","conversationUpdate","general"));
        ((tools.jackson.databind.node.ObjectNode)activity.path("conversation")).put("conversationType","channel");
        activity.putArray("membersAdded").addObject().put("id","ordinary-user");
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams_installation_routes",Integer.class)).isZero();
        activity.put("id","bot-added");activity.putArray("membersAdded").addObject().put("id","28:"+CLIENT);
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        activity.remove("membersAdded");activity.put("id","bot-removed").put("timestamp","2026-11-19T12:00:01Z");
        activity.putArray("membersRemoved").addObject().put("id",CLIENT);
        assertThat(post(json.writeValueAsString(activity),token()).statusCode()).isEqualTo(200);
        assertThat(new TeamsInstallationRouteStore(jdbc).find(integration,UUID.fromString(TEAM)).active()).isFalse();
    }
}
