package com.unifiedsupportinbox.provider.internal;

import static org.assertj.core.api.Assertions.*;
import com.unifiedsupportinbox.*;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.provider.HistoryRecoveryAdapter;
import com.unifiedsupportinbox.provider.HistoryRecoveryAdapter.*;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.*;

@Tag("integration")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK, properties="usi.readstate.snooze-worker.enabled=false")
@ActiveProfiles("test")
class HistoryRecoveryIntegrationTests {
    static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES=TestInfrastructure.postgres();
    @Autowired HistoryRecoveryStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired List<HistoryRecoveryAdapter> adapters;
    @Autowired ApplicationContext context;
    @Autowired InboundEventStore events;
    @Autowired InboundMessageCommandHandler messages;
    UUID integration,channel;String provider;
    @DynamicPropertySource static void infrastructure(DynamicPropertyRegistry r) {
        POSTGRES.start();r.add("spring.datasource.url",POSTGRES::getJdbcUrl);r.add("spring.datasource.username",POSTGRES::getUsername);
        r.add("spring.datasource.password",POSTGRES::getPassword);r.add("spring.datasource.driver-class-name",POSTGRES::getDriverClassName);
        r.add("spring.flyway.enabled",()->true);r.add("spring.jpa.hibernate.ddl-auto",()->"validate");
        r.add("usi.outbox.relay-enabled",()->false);r.add("usi.bootstrap-admin.enabled",()->false);
    }
    @AfterAll static void stop(){POSTGRES.stop();}
    @BeforeEach void reset(){TestInfrastructure.resetPostgres(POSTGRES);}
    void fixture(String provider) {
        this.provider=provider;
        integration=jdbc.queryForObject("INSERT INTO integrations(provider,display_name,status,health,secret_ref) VALUES (?,'Synthetic recovery','ENABLED','HEALTHY','synthetic/recovery') RETURNING id",UUID.class,provider);
        UUID customer=jdbc.queryForObject("INSERT INTO customers(name) VALUES ('Recovery customer') RETURNING id",UUID.class);
        if(provider.equals("TEAMS"))jdbc.update("INSERT INTO teams_instance_binding(integration_id,team_id,default_customer_id) VALUES (?,?::uuid,?)",integration,"11111111-1111-1111-1111-111111111111",customer);
        channel=jdbc.queryForObject("INSERT INTO channels(integration_id,external_channel_id,name,customer_id,grouping_strategy,active) VALUES (?,'C-RECOVERY','recovery',?,?,TRUE) RETURNING id",UUID.class,integration,customer,provider.equals("SLACK")?"SLACK_ROOT_THREAD":"TEAMS_ROOT_REPLIES");
        jdbc.update("UPDATE channels SET metadata_json='{\"teamsContextType\":\"standardChannel\",\"teamsTeamId\":\"11111111-1111-1111-1111-111111111111\"}'::jsonb WHERE id=?",channel);
        jdbc.update("INSERT INTO teams_conversation_routes(integration_id,external_channel_id,thread_key,connector_conversation_id,service_url,bot_id,context_type) VALUES (?,'C-RECOVERY','','C-RECOVERY','https://smba.trafficmanager.net/emea/','28:synthetic','standardChannel')",integration);
        assertThat(store.view(integration).settings().enabled()).isFalse();
        store.save(integration,new HistoryRecoveryStore.Settings(true,false,30,2880,null,null));
    }
    HistoryRecoveryAdapter adapter(){return adapters.stream().filter(a->a.provider().equals(provider)).findFirst().orElseThrow();}
    String id(Instant at){return provider.equals("SLACK")?at.getEpochSecond()+".000001":Long.toString(at.toEpochMilli());}
    JsonNode payload(String id,Instant sent,String thread) {
        if(provider.equals("SLACK"))return json.readTree("{\"ts\":\""+id+"\",\"thread_ts\":\""+thread+"\",\"user\":\"human\",\"text\":\"recovered\"}");
        return json.readTree("{\"id\":\""+id+"\",\"createdDateTime\":\""+sent+"\",\"from\":{\"user\":{\"id\":\"human\",\"displayName\":\"Customer\"}},\"body\":{\"content\":\"recovered\"}}");
    }
    void processInbound() {
        var worker=context.getBean(provider.equals("SLACK")?"slackInboundWorker":"teamsInboundWorker");
        for(UUID event:jdbc.query("SELECT id FROM inbound_events WHERE resync_task_id IS NOT NULL ORDER BY received_at,id",(rs,n)->rs.getObject(1,UUID.class)))
            ReflectionTestUtils.invokeMethod(worker,"process",event);
    }
    @ParameterizedTest @CsvSource({"SLACK,manual","SLACK,automatic","TEAMS,manual","TEAMS,automatic"})
    void restoredMessagesAreUnreadMarkedAndSlaStartsAtDurableAdditionWithWebhookDedup(String provider,String source) throws Exception {
        fixture(provider);
        jdbc.update("INSERT INTO users(email,display_name,role,active) VALUES ('recovery@example.test','Viewer','USER',TRUE)");
        Instant sent=Instant.now().minusSeconds(7200),now=Instant.now();String root=id(sent.minusSeconds(86400));String message=id(sent);
        UUID run=store.start(integration,sent.minusSeconds(1),source,now);
        Task roots=store.claim().orElseThrow();
        store.commit(roots,adapter(),new Page(List.of(),List.of(root),null));
        Task replies=store.claim().orElseThrow();
        store.commit(replies,adapter(),new Page(List.of(payload(message,sent,root)),List.of(),null));
        processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT recovery_source FROM messages",String.class)).isEqualTo(source);
        assertThat(jdbc.queryForObject("SELECT provider_created_at<created_at-INTERVAL '1 hour' FROM messages",Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT s.first_response_started_at=m.created_at FROM case_sla s JOIN messages m ON m.case_id=s.case_id",Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_read_states",Integer.class)).isEqualTo(1);
        var before=jdbc.queryForMap("SELECT first_response_started_at,first_response_due_at FROM case_sla");
        var event=events.persistAuthenticated(provider,integration,"webhook-duplicate","{}","webhook");
        var duplicate=new InboundMessageCommandHandler.Command(event.id(),integration,channel,IntegrationProvider.valueOf(provider),"webhook-duplicate","C-RECOVERY",message,root,"human","duplicate",InboundMessageCommandHandler.Mutation.CREATE,sent,"webhook");
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(()->messages.handle(duplicate));var second=executor.submit(()->messages.handle(duplicate));
            assertThat(first.get().created()).isFalse();assertThat(second.get().created()).isFalse();
        }
        assertThat(jdbc.queryForMap("SELECT first_response_started_at,first_response_due_at FROM case_sla")).isEqualTo(before);
        assertThat(store.view(integration).runs().getFirst().id()).isEqualTo(run);
        assertThat(store.view(integration).runs().getFirst().channels().getFirst().added()).isEqualTo(1);
        assertThat(store.view(integration).runs().getFirst().channels().getFirst().status()).isEqualTo("SUCCEEDED");
        // A new customer message after a completed response starts exactly one NRT at insertion time.
        jdbc.update("UPDATE case_sla SET first_response_completed_at=CURRENT_TIMESTAMP,last_response_sender='SUPPORT'");
        assertThat(messages.handle(duplicate).created()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_next_response_cycles",Integer.class)).isZero();
        UUID next=store.start(integration,null,source,Instant.now());Task nextRoots=store.claim().orElseThrow();
        store.commit(nextRoots,adapter(),new Page(List.of(),List.of(root),null));
        Task nextReply=store.claim().orElseThrow();String reply=id(sent.plusSeconds(1));
        store.commit(nextReply,adapter(),new Page(List.of(payload(reply,sent.plusSeconds(1),root)),List.of(),null));processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_next_response_cycles",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT n.started_at=m.created_at FROM case_next_response_cycles n JOIN messages m ON m.id=n.opening_message_id",Boolean.class)).isTrue();
    }
    @ParameterizedTest @CsvSource({"SLACK","TEAMS"})
    void normalMessageKeepsItsProvenanceAndSlaAfterRescan(String provider) {
        fixture(provider);Instant sent=Instant.now().minusSeconds(7200);String message=id(sent);
        var event=events.persistAuthenticated(provider,integration,"live","{}","live");
        var result=messages.handle(new InboundMessageCommandHandler.Command(event.id(),integration,channel,IntegrationProvider.valueOf(provider),"live","C-RECOVERY",message,message,"human","live",InboundMessageCommandHandler.Mutation.CREATE,sent,"live"));
        var before=jdbc.queryForMap("SELECT first_response_started_at,first_response_due_at FROM case_sla");
        store.start(integration,null,"manual",Instant.now());Task task=store.claim().orElseThrow();
        store.commit(task,adapter(),new Page(List.of(payload(message,sent,message)),List.of(),null));processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT recovery_source FROM messages WHERE id=?",String.class,result.messageId())).isNull();
        assertThat(jdbc.queryForMap("SELECT first_response_started_at,first_response_due_at FROM case_sla")).isEqualTo(before);
        assertThat(store.view(integration).runs().getFirst().channels().getFirst().added()).isZero();
    }
    @ParameterizedTest @CsvSource({"SLACK","TEAMS"})
    void twoHourProviderOutagePreservesCheckpointAndResumesWithFencedLease(String provider) {
        fixture(provider);Instant now=Instant.now();store.start(integration,null,"manual",now);
        Task original=store.claim().orElseThrow();store.commit(original,adapter(),new Page(List.of(),List.of(),"second-page"));
        Task second=store.claim().orElseThrow();assertThat(second.cursor()).isEqualTo("second-page");
        // 240 deterministic 30-second failures model two hours without sleeps or shortened production retries.
        for(int i=0;i<240;i++) {store.fail(second,"SYNTHETIC_PROVIDER_HTTP_503",Duration.ofSeconds(30));
            assertThat(store.view(integration).runs().getFirst().channels().getFirst().status()).isEqualTo("WAITING");
            jdbc.update("UPDATE integration_resync_tasks SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1 second'");second=store.claim().orElseThrow();assertThat(second.cursor()).isEqualTo("second-page");}
        jdbc.update("UPDATE integration_resync_tasks SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second'");
        Task restarted=store.claim().orElseThrow();assertThat(restarted.lease()).isNotEqualTo(second.lease());
        store.commit(second,adapter(),new Page(List.of(),List.of(),null));assertThat(store.view(integration).runs().getFirst().channels().getFirst().status()).isEqualTo("RUNNING");
        store.commit(restarted,adapter(),new Page(List.of(),List.of(),null));assertThat(store.view(integration).runs().getFirst().channels().getFirst().status()).isEqualTo("SUCCEEDED");
    }
    @ParameterizedTest @CsvSource({"SLACK","TEAMS"})
    void overdueScheduleUsesCurrentWindowAndPermissionFailureIsPerChannel(String provider) {
        fixture(provider);store.save(integration,new HistoryRecoveryStore.Settings(true,true,30,2880,null,null));
        jdbc.update("""
                INSERT INTO channels(integration_id,external_channel_id,name,customer_id,grouping_strategy,active,metadata_json)
                SELECT integration_id,'C-SECOND','second',customer_id,grouping_strategy,TRUE,metadata_json FROM channels WHERE id=?
                """,channel);
        jdbc.update("UPDATE integration_resync_settings SET next_run_at=CURRENT_TIMESTAMP-INTERVAL '2 hours'");
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        // Reconstruct the scheduler's repository after the simulated outage; no in-memory deadline survives.
        var restarted=new HistoryRecoveryStore(jdbc,json);
        new org.springframework.transaction.support.TransactionTemplate(context.getBean(org.springframework.transaction.PlatformTransactionManager.class))
                .executeWithoutResult(status->restarted.schedule(now));Task task=store.claim().orElseThrow();
        assertThat(task.source()).isEqualTo("automatic");assertThat(task.from()).isEqualTo(now.minusSeconds(172800));
        assertThat(store.settings(integration).nextRunAt()).isEqualTo(now.plusSeconds(1800));
        store.fail(task,provider+"_HISTORY_HTTP_403",null);
        Task independent=store.claim().orElseThrow();
        store.commit(independent,adapter(),new Page(List.of(),List.of(),null));
        var channels=store.view(integration).runs().getFirst().channels();
        assertThat(channels).hasSize(2);
        assertThat(channels.stream().filter(c->c.channelId().equals(task.channelId())).findFirst().orElseThrow())
                .satisfies(c->{assertThat(c.status()).isEqualTo("INCOMPLETE");assertThat(c.errorCode()).isEqualTo(provider+"_HISTORY_HTTP_403");});
        assertThat(channels.stream().filter(c->c.channelId().equals(independent.channelId())).findFirst().orElseThrow().status()).isEqualTo("SUCCEEDED");
        store.save(integration,new HistoryRecoveryStore.Settings(false,false,30,2880,null,null));
        assertThat(store.settings(integration).nextRunAt()).isNull();
    }
    @ParameterizedTest @CsvSource({"SLACK","TEAMS"})
    void concurrentFirstWebhookAndResyncInsertOneMessageCaseAndSlaEvenAfterResolution(String provider) throws Exception {
        fixture(provider);Instant sent=Instant.now().minusSeconds(7200);String message=id(sent);
        store.start(integration,null,"manual",Instant.now());Task task=store.claim().orElseThrow();
        store.commit(task,adapter(),new Page(List.of(payload(message,sent,message)),List.of(),null));
        UUID recovery=jdbc.queryForObject("SELECT id FROM inbound_events WHERE resync_task_id=?",UUID.class,task.id());
        var webhook=events.persistAuthenticated(provider,integration,"live-race","{}","live-race");
        var recovered=new InboundMessageCommandHandler.Command(recovery,integration,channel,IntegrationProvider.valueOf(provider),"recovery-race","C-RECOVERY",message,message,"human","recovered",InboundMessageCommandHandler.Mutation.CREATE,sent,"resync-race");
        var normal=new InboundMessageCommandHandler.Command(webhook.id(),integration,channel,IntegrationProvider.valueOf(provider),"live-race","C-RECOVERY",message,message,"human","live",InboundMessageCommandHandler.Mutation.CREATE,sent,"live-race");
        var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(()->{start.await();return messages.handle(recovered);});
            var second=executor.submit(()->{start.await();return messages.handle(normal);});start.countDown();
            var r=first.get();var w=second.get();assertThat(r.caseId()).isEqualTo(w.caseId());
            assertThat(r.created() ^ w.created()).isTrue();
            assertThat(jdbc.queryForObject("SELECT recovery_source FROM messages",String.class)).isEqualTo(r.created()?"manual":null);
            jdbc.update("UPDATE cases SET status='RESOLVED',resolution_category='SOLVED',resolved_at=CURRENT_TIMESTAMP WHERE id=?",r.caseId());
            assertThat(messages.handle(normal).caseId()).isEqualTo(r.caseId());
            assertThat(messages.handle(recovered).created()).isFalse();
        }
        for(String table:List.of("messages","cases","case_sla"))assertThat(jdbc.queryForObject("SELECT count(*) FROM "+table,Integer.class)).isEqualTo(1);
    }
    @Test void rateLimitDefersNewThreadTasksAndDisabledChannelsAreNotScanned() {
        fixture("SLACK");jdbc.update("UPDATE channels SET ignored=TRUE WHERE id=?",channel);
        store.start(integration,null,"manual",Instant.now());assertThat(store.claim()).isEmpty();
        jdbc.update("UPDATE channels SET ignored=FALSE WHERE id=?",channel);
        store.start(integration,null,"manual",Instant.now());Task root=store.claim().orElseThrow();
        store.commit(root,adapter(),new Page(List.of(),List.of("old-thread"),"next-page"));
        Task page=store.claim().orElseThrow();store.fail(page,"SLACK_RATE_LIMITED",Duration.ofMinutes(2));
        assertThat(store.claim()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT provider_retry_at>CURRENT_TIMESTAMP+INTERVAL '1 minute' FROM integration_resync_settings",Boolean.class)).isTrue();
    }
    @ParameterizedTest @CsvSource({"SLACK","TEAMS"})
    void manualAllHistoryStreamsOldAndNewPostsWhileTheNextPageIsStillQueued(String provider) {
        fixture(provider);Instant now=Instant.now();Instant old=now.minusSeconds(86400*25),recent=now.minusSeconds(60);
        store.start(integration,null,"manual",now);Task first=store.claim().orElseThrow();
        store.commit(first,adapter(),new Page(List.of(payload(id(old),old,id(old))),List.of(),"page-two"));processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages",Integer.class)).isEqualTo(1);
        assertThat(store.view(integration).runs().getFirst().channels().getFirst().status()).isEqualTo("RUNNING");
        Task next=store.claim().orElseThrow();assertThat(next.cursor()).isEqualTo("page-two");assertThat(next.from()).isNull();
        store.commit(next,adapter(),new Page(List.of(payload(id(recent),recent,id(recent))),List.of(),null));processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases",Integer.class)).isEqualTo(2);
        assertThat(store.view(integration).runs().getFirst().channels().getFirst().added()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"THREAD_BASED,manual,2", "THREAD_BASED,automatic,2", "CHANNEL_BASED,manual,1", "CHANNEL_BASED,automatic,1"})
    void teamsRecoveryHonorsConversationModeAndDeduplicatesLaterCallbacks(String mode, String source, int caseCount) {
        fixture("TEAMS");
        jdbc.update("UPDATE integrations SET config_json=jsonb_build_object('teamsConversationMode',?::text) WHERE id=?", mode, integration);
        Instant now = Instant.now();
        Instant first = now.minusSeconds(120);
        Instant second = now.minusSeconds(60);
        String firstRoot = id(first);
        String secondRoot = id(second);
        store.start(integration, now.minusSeconds(180), source, now);
        Task task = store.claim().orElseThrow();
        store.commit(task, adapter(), new Page(List.of(payload(firstRoot, first, firstRoot), payload(secondRoot, second, secondRoot)), List.of(), null));
        processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases", Integer.class)).isEqualTo(caseCount);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE recovery_source=?", Integer.class, source)).isEqualTo(2);

        var callback = events.persistAuthenticated("TEAMS", integration, "after-recovery", "{}", "webhook");
        var duplicate = messages.handle(new InboundMessageCommandHandler.Command(callback.id(), integration, channel,
                IntegrationProvider.TEAMS, "after-recovery", "C-RECOVERY", firstRoot, firstRoot, "human", "duplicate",
                InboundMessageCommandHandler.Mutation.CREATE, first, "webhook"));
        assertThat(duplicate.created()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isEqualTo(2);
        assertThat(store.view(integration).runs().getFirst().channels().getFirst().status()).isEqualTo("SUCCEEDED");
    }

    UUID answeredCustomerCase(String root, Instant sent) {
        var event = events.persistAuthenticated(provider, integration, "customer-root", "{}", "customer-root");
        UUID caseId = messages.handle(new InboundMessageCommandHandler.Command(event.id(), integration, channel,
                IntegrationProvider.valueOf(provider), "customer-root", "C-RECOVERY", root, root, "human", "question",
                InboundMessageCommandHandler.Mutation.CREATE, sent, "customer-root")).caseId();
        jdbc.update("UPDATE case_sla SET first_response_completed_at=CURRENT_TIMESTAMP,last_response_sender='SUPPORT'");
        return caseId;
    }

    UUID supportAccountReply(UUID caseId, String root, String status, String externalId) {
        UUID operator = jdbc.queryForObject("INSERT INTO users(email,display_name,role,active) VALUES ('operator@example.test','Operator','USER',TRUE) RETURNING id", UUID.class);
        return jdbc.queryForObject("""
                INSERT INTO messages (case_id,external_message_id,external_thread_key,kind,author_user_id,author_name,
                    body,body_format,inbound,delivery_status,correlation_id,sender_mode)
                VALUES (?,?,?,'SUPPORT',?,'Operator','our reply','PLAIN_TEXT',FALSE,?,'synthetic-reply','SUPPORT_ACCOUNT')
                RETURNING id
                """, UUID.class, caseId, externalId, root, operator, status);
    }

    void assertReplyStaysSingleWithoutNewSla(String externalId) {
        assertThat(jdbc.queryForList("SELECT kind FROM messages WHERE external_message_id=?", String.class, externalId))
                .containsExactly("SUPPORT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_sla", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_next_response_cycles", Integer.class)).isZero();
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void sentSupportReplyFoundByRestartedHistoryAfterResolutionStaysOneEntry(String provider) {
        fixture(provider);
        Instant sent = Instant.now().minusSeconds(7200);
        String root = id(sent), replyId = id(sent.plusSeconds(60));
        UUID caseId = answeredCustomerCase(root, sent);
        supportAccountReply(caseId, root, "SENT", replyId);
        jdbc.update("UPDATE cases SET status='RESOLVED',resolution_category='SOLVED',resolved_at=CURRENT_TIMESTAMP WHERE id=?", caseId);

        store.start(integration, null, "automatic", Instant.now());
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(root), null));
        store.claim().orElseThrow();
        jdbc.update("UPDATE integration_resync_tasks SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE status='RUNNING'");
        Task restarted = store.claim().orElseThrow();
        store.commit(restarted, adapter(), new Page(List.of(payload(replyId, sent.plusSeconds(60), root)), List.of(), null));
        processInbound();

        assertReplyStaysSingleWithoutNewSla(replyId);
    }

    @Test
    void slackWebhookBeforeSendResultMatchesClientMessageIdAndKeepsManualAccountMessage() {
        fixture("SLACK");
        Instant sent = Instant.now().minusSeconds(7200);
        String root = id(sent), replyId = id(sent.plusSeconds(60)), manualId = id(sent.plusSeconds(120));
        UUID caseId = answeredCustomerCase(root, sent);
        UUID reply = supportAccountReply(caseId, root, "SENDING", null);
        String echo = "{\"type\":\"message\",\"channel\":\"C-RECOVERY\",\"channel_type\":\"channel\",\"ts\":\"" + replyId
                + "\",\"thread_ts\":\"" + root + "\",\"user\":\"U-SHARED\",\"text\":\"our reply\",\"client_msg_id\":\"" + reply + "\"}";
        var webhook = events.persistAuthenticated("SLACK", integration, "early-echo",
                "{\"type\":\"event_callback\",\"event_id\":\"early-echo\",\"event\":" + echo + "}", "early-echo");

        ReflectionTestUtils.invokeMethod(context.getBean("slackInboundWorker"), "process", webhook.id());

        assertThat(jdbc.queryForList("SELECT id FROM messages WHERE external_message_id=? AND kind='CUSTOMER'", UUID.class, replyId)).isEmpty();
        // The HTTP send result arrives only now; history then returns the same provider message.
        jdbc.update("UPDATE messages SET delivery_status='SENT',external_message_id=? WHERE id=?", replyId, reply);
        store.start(integration, null, "automatic", Instant.now());
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(root), null));
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(json.readTree(echo)), List.of(), "manual-page"));
        processInbound();
        assertReplyStaysSingleWithoutNewSla(replyId);

        // Same account, but typed by hand: an unrelated client_msg_id must not be discarded by author.
        var manual = json.readTree(echo.replace(replyId, manualId).replace(reply.toString(), UUID.randomUUID().toString()));
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(manual), List.of(), null));
        processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE external_message_id=?", Integer.class, manualId)).isEqualTo(1);
    }

    static final Duration WINDOW = Duration.ofHours(2);
    static final Duration MAX_OVERLAP = Duration.ofHours(1);

    static Instant hoursBefore(Instant now, int hours) {
        return now.minus(Duration.ofHours(hours));
    }

    static Instant currentMicros() {
        return Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    void automaticFixture(String provider) {
        fixture(provider);
        store.save(integration, new HistoryRecoveryStore.Settings(true, true, 30, (int) WINDOW.toMinutes(), null, null));
        monitoredSince(channel, hoursBefore(Instant.now(), 720));
    }

    void monitoredSince(UUID monitored, Instant since) {
        jdbc.update("UPDATE channels SET monitoring_since=? WHERE id=?", since.atOffset(ZoneOffset.UTC), monitored);
    }

    void scheduleAutomaticRun(Instant at) {
        jdbc.update("UPDATE integration_resync_settings SET next_run_at=?", at.minusSeconds(1).atOffset(ZoneOffset.UTC));
        store.schedule(at);
    }

    void completeAutomaticRun(Instant at) {
        scheduleAutomaticRun(at);
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(), null));
    }

    static void assertResumesFrom(Task task, Instant checkpoint) {
        assertThat(task.from()).isBeforeOrEqualTo(checkpoint).isAfterOrEqualTo(checkpoint.minus(MAX_OVERLAP));
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void twelveHourOutageResumesEachChannelFromItsOwnCheckpoint(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros(), checkpoint = hoursBefore(now, 12);
        completeAutomaticRun(checkpoint);
        UUID newChannel = jdbc.queryForObject("""
                INSERT INTO channels(integration_id,external_channel_id,name,customer_id,grouping_strategy,active,metadata_json)
                SELECT integration_id,'C-SECOND','second',customer_id,grouping_strategy,TRUE,metadata_json FROM channels WHERE id=?
                RETURNING id
                """, UUID.class, channel);
        monitoredSince(newChannel, hoursBefore(now, 720));

        scheduleAutomaticRun(now);
        Map<UUID, Task> tasks = new HashMap<>();
        for (int i = 0; i < 2; i++) {
            Task task = store.claim().orElseThrow();
            tasks.put(task.channelId(), task);
        }

        assertThat(tasks.get(newChannel).from()).isEqualTo(now.minus(WINDOW));
        assertResumesFrom(tasks.get(channel), checkpoint);
        assertThat(tasks.get(channel).until()).isEqualTo(now);
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void newReplyToOldThreadInsideOutageIsRecoveredOnceWithoutItsRoot(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros(), rootSent = hoursBefore(now, 48), replySent = hoursBefore(now, 10);
        String root = id(rootSent), reply = id(replySent);
        UUID caseId = answeredCustomerCase(root, rootSent);
        completeAutomaticRun(hoursBefore(now, 12));

        scheduleAutomaticRun(now);
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(root), null));
        Task replies = store.claim().orElseThrow();

        assertThat(replies.includes(replySent)).as("reply sent during the outage is in range").isTrue();
        assertThat(replies.includes(rootSent)).as("old root stays out of range").isFalse();
        Page page = new Page(List.of(payload(reply, replySent, root)), List.of(), null);
        store.commit(replies, adapter(), page);
        store.commit(replies, adapter(), page);
        processInbound();
        processInbound();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE external_message_id=?", Integer.class, reply)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT DISTINCT case_id FROM messages", UUID.class)).containsExactly(caseId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_next_response_cycles", Integer.class)).isEqualTo(1);
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void failedAutomaticAndManualScansDoNotAdvanceCheckpoint(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros(), checkpoint = hoursBefore(now, 12);
        completeAutomaticRun(checkpoint);
        scheduleAutomaticRun(hoursBefore(now, 8));
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(), "second-page"));
        store.fail(store.claim().orElseThrow(), provider + "_HISTORY_HTTP_403", null);
        store.start(integration, hoursBefore(now, 7), "manual", hoursBefore(now, 6));
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(), null));

        scheduleAutomaticRun(now);

        assertResumesFrom(store.claim().orElseThrow(), checkpoint);
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void unprocessedRecoveredEventDoesNotAdvanceCheckpoint(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros(), checkpoint = hoursBefore(now, 12), sent = hoursBefore(now, 9);
        completeAutomaticRun(checkpoint);
        scheduleAutomaticRun(hoursBefore(now, 8));
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(payload(id(sent), sent, id(sent))), List.of(), null));

        scheduleAutomaticRun(now);

        assertResumesFrom(store.claim().orElseThrow(), checkpoint);
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void restartedRangeResumesThenBacklogStartsAtItsPersistedUntil(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros(), interrupted = hoursBefore(now, 6);
        completeAutomaticRun(hoursBefore(now, 12));
        scheduleAutomaticRun(interrupted);
        store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(), "second-page"));
        Task beforeRestart = store.claim().orElseThrow();
        jdbc.update("UPDATE integration_resync_tasks SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE status='RUNNING'");

        scheduleAutomaticRun(now);
        Task resumed = store.claim().orElseThrow();
        assertThat(resumed.runId()).isEqualTo(beforeRestart.runId());
        assertThat(resumed.cursor()).isEqualTo("second-page");
        assertThat(resumed.until()).isEqualTo(interrupted);
        store.commit(resumed, adapter(), new Page(List.of(), List.of(), null));
        scheduleAutomaticRun(now);

        assertResumesFrom(store.claim().orElseThrow(), interrupted);
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void recentCheckpointKeepsTheWiderConfiguredWindow(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros();
        completeAutomaticRun(now.minusSeconds(600));

        scheduleAutomaticRun(now);

        assertThat(store.claim().orElseThrow().from()).isEqualTo(now.minus(WINDOW));
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void deliberatelyDisabledRecoveryIsNotBackfilledFromOldCheckpoint(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros();
        completeAutomaticRun(hoursBefore(now, 12));
        store.save(integration, new HistoryRecoveryStore.Settings(false, false, 30, (int) WINDOW.toMinutes(), null, null));
        store.save(integration, new HistoryRecoveryStore.Settings(true, true, 30, (int) WINDOW.toMinutes(), null, null));

        scheduleAutomaticRun(now);

        assertThat(store.claim().orElseThrow().from()).isAfterOrEqualTo(now.minus(WINDOW));
    }

    @ParameterizedTest @CsvSource({"SLACK", "TEAMS"})
    void automaticRecoveryNeverReachesBeforeMonitoringStart(String provider) {
        automaticFixture(provider);
        Instant now = currentMicros(), monitoringStart = hoursBefore(now, 1);
        completeAutomaticRun(hoursBefore(now, 12));
        monitoredSince(channel, monitoringStart);

        scheduleAutomaticRun(now);

        assertThat(store.claim().orElseThrow().from()).isEqualTo(monitoringStart);
    }

    @Test
    void automaticRecoveryResumesTwelveHourGapFromLastSuccessfulUntil() throws Exception {
        for (String provider : List.of("SLACK", "TEAMS")) {
            reset();
            fixture(provider);
            store.save(integration, new HistoryRecoveryStore.Settings(true, true, 30, 120, null, null));

            Instant checkpoint = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS)
                    .plus(Duration.ofDays(1));
            Instant afterOutage = checkpoint.plus(Duration.ofHours(12));

            var transactions = new org.springframework.transaction.support.TransactionTemplate(
                    context.getBean(org.springframework.transaction.PlatformTransactionManager.class));

            transactions.executeWithoutResult(status -> store.schedule(checkpoint));
            Task initial = store.claim().orElseThrow();
            assertThat(initial.from()).isEqualTo(checkpoint.minus(Duration.ofHours(2)));
            store.commit(initial, adapter(), new Page(List.of(), List.of(), null));

            store.start(integration, null, "manual", checkpoint.plus(Duration.ofHours(11)));
            store.commit(store.claim().orElseThrow(), adapter(), new Page(List.of(), List.of(), null));

            var restarted = new HistoryRecoveryStore(jdbc, json);
            transactions.executeWithoutResult(status -> restarted.schedule(afterOutage));

            Task roots = store.claim().orElseThrow();
            assertThat(roots.source()).isEqualTo("automatic");
            assertThat(roots.from()).isBefore(checkpoint)
                    .isAfter(checkpoint.minus(Duration.ofHours(2)));

            Instant sent = checkpoint.plus(Duration.ofHours(1));
            String root = id(checkpoint.minus(Duration.ofHours(6)));
            String reply = id(sent);

            store.commit(roots, adapter(), new Page(List.of(), List.of(root), "second-page"));
            Task interrupted = store.claim().orElseThrow();
            jdbc.update("UPDATE integration_resync_tasks SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second'");

            Task resumed = store.claim().orElseThrow();
            assertThat(resumed.cursor()).isEqualTo("second-page");
            assertThat(resumed.from()).isEqualTo(roots.from());
            assertThat(resumed.lease()).isNotEqualTo(interrupted.lease());

            Page lastPage = new Page(List.of(), List.of(), null);
            store.commit(interrupted, adapter(), lastPage);
            store.commit(resumed, adapter(), lastPage);

            Task replies = store.claim().orElseThrow();
            Page replyPage = new Page(List.of(payload(reply, sent, root)), List.of(), null);
            store.commit(replies, adapter(), replyPage);
            store.commit(replies, adapter(), replyPage);

            var event = events.persistAuthenticated(provider, integration, "outage-webhook", "{}", "webhook");
            var webhook = new InboundMessageCommandHandler.Command(
                    event.id(), integration, channel, IntegrationProvider.valueOf(provider),
                    "outage-webhook", "C-RECOVERY", reply, root, "human", "recovered",
                    InboundMessageCommandHandler.Mutation.CREATE, sent, "webhook");

            var start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var history = executor.submit(() -> {
                    start.await();
                    processInbound();
                    return null;
                });
                var live = executor.submit(() -> {
                    start.await();
                    return messages.handle(webhook);
                });
                start.countDown();
                history.get();
                assertThat(live.get().caseId())
                        .isEqualTo(jdbc.queryForObject("SELECT case_id FROM messages", UUID.class));
            }

            for (String table : List.of("messages", "cases", "case_sla")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class))
                        .isEqualTo(1);
            }

            assertThat(store.view(integration).runs().getFirst().channels().getFirst().status())
                    .isEqualTo("SUCCEEDED");

            transactions.executeWithoutResult(status ->
                    restarted.schedule(afterOutage.plus(Duration.ofHours(12))));

            assertThat(store.claim().orElseThrow().from())
                    .isBefore(afterOutage)
                    .isAfter(afterOutage.minus(Duration.ofHours(2)));
        }
    }
}
