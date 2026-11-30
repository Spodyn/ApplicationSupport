package com.unifiedsupportinbox.channel.internal;

import static org.assertj.core.api.Assertions.*;
import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.channel.TeamsConversationConfiguration.*;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.*;

@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = "usi.readstate.snooze-worker.enabled=false")
@ActiveProfiles("test")
class TeamsConversationConfigurationIntegrationTests {
    static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES=TestInfrastructure.postgres();
    @DynamicPropertySource static void infrastructure(DynamicPropertyRegistry r){POSTGRES.start();r.add("spring.datasource.url",POSTGRES::getJdbcUrl);r.add("spring.datasource.username",POSTGRES::getUsername);r.add("spring.datasource.password",POSTGRES::getPassword);r.add("spring.datasource.driver-class-name",POSTGRES::getDriverClassName);r.add("spring.flyway.enabled",()->true);r.add("spring.jpa.hibernate.ddl-auto",()->"validate");}
    @Autowired JdbcTemplate jdbc;
    @Autowired TeamsConversationConfigurationService settings;
    UUID integration,channel,other,customer,user;
    org.springframework.security.core.Authentication admin;
    @BeforeEach void reset(){
        TestInfrastructure.resetPostgres(POSTGRES);
        user=jdbc.queryForObject("INSERT INTO users(email,display_name,role,active) VALUES ('mode-admin@example.test','Admin','ADMIN',true) RETURNING id",UUID.class);
        admin=new UsernamePasswordAuthenticationToken(user.toString(),"",List.of(new SimpleGrantedAuthority("manage_integrations")));
        integration=jdbc.queryForObject("INSERT INTO integrations(provider,display_name) VALUES ('TEAMS','Teams') RETURNING id",UUID.class);
        customer=jdbc.queryForObject("INSERT INTO customers(name) VALUES ('Customer') RETURNING id",UUID.class);
        channel=channel("one");other=channel("two");
    }
    UUID channel(String external){return jdbc.queryForObject("INSERT INTO channels(integration_id,external_channel_id,name,grouping_strategy,metadata_json,customer_id) VALUES (?,?,?,'TEAMS_ROOT_REPLIES','{\"teamsContextType\":\"standardChannel\"}'::jsonb,?) RETURNING id",UUID.class,integration,external,external,customer);}
    UUID active(UUID ch,String thread){return jdbc.queryForObject("INSERT INTO cases(integration_id,channel_id,customer_id,provider,external_conversation_id,external_thread_key) VALUES (?,?,?,'TEAMS','channel',?) RETURNING id",UUID.class,integration,ch,customer,thread);}
    @Test void existingDefaultsInheritAndOverridesPersistWithAuditAndRealtime(){
        var initial=settings.list(admin).getFirst();assertThat(initial.defaultMode()).isEqualTo(Mode.THREAD_BASED);assertThat(initial.revision()).isZero();
        var defaulted=settings.setDefault(admin,integration,Mode.CHANNEL_BASED,0);
        assertThat(defaulted.channels()).allSatisfy(c->assertThat(c.effectiveMode()).isEqualTo(Mode.CHANNEL_BASED));
        settings.setChannel(admin,channel,Selection.THREAD_BASED,1);
        var loaded=settings.list(admin).getFirst();assertThat(loaded.revision()).isEqualTo(2);
        assertThat(loaded.channels().stream().filter(c->c.channelId().equals(channel)).findFirst().orElseThrow().effectiveMode()).isEqualTo(Mode.THREAD_BASED);
        settings.setChannel(admin,channel,Selection.INHERIT,2);
        assertThat(settings.list(admin).getFirst().channels()).allSatisfy(c->assertThat(c.effectiveMode()).isEqualTo(Mode.CHANNEL_BASED));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action='TEAMS_CONVERSATION_MODE_UPDATED'",Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type='application.settings_changed'",Integer.class)).isPositive();
    }
    @Test void ambiguousInheritedChannelRollsBackTheEntireDefaultChange(){
        active(channel,"a");active(other,"b");active(other,"c");
        assertThatThrownBy(()->settings.setDefault(admin,integration,Mode.CHANNEL_BASED,0)).isInstanceOf(ApiProblemException.class).hasMessageContaining("AMBIGUOUS");
        assertThat(settings.list(admin).getFirst().defaultMode()).isEqualTo(Mode.THREAD_BASED);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases WHERE teams_conversation_mode IS NOT NULL",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action='TEAMS_CONVERSATION_MODE_UPDATED'",Integer.class)).isZero();
    }
    @Test void singleActiveCaseCanBeAdoptedWithoutMergingOrChangingItsIdentity(){
        var id=active(channel,"root");settings.setChannel(admin,channel,Selection.CHANNEL_BASED,0);
        assertThat(jdbc.queryForObject("SELECT teams_conversation_mode FROM cases WHERE id=?",String.class,id)).isEqualTo("CHANNEL_BASED");
        assertThat(jdbc.queryForObject("SELECT external_thread_key FROM cases WHERE id=?",String.class,id)).isEqualTo("root");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases",Integer.class)).isEqualTo(1);
    }
    @Test void historicalTerminalFailureDoesNotPermanentlyBlockChangingConversationMode(){
        UUID closed=active(channel,"old-root");
        jdbc.update("UPDATE cases SET status='RESOLVED',resolution_category='SOLVED',resolved_at=CURRENT_TIMESTAMP WHERE id=?",closed);
        jdbc.update("INSERT INTO messages(case_id,kind,author_user_id,body,inbound,delivery_status,correlation_id) VALUES (?,'SUPPORT',?,'Historical route failure',false,'FAILED','history-test')",closed,user);
        settings.setDefault(admin,integration,Mode.CHANNEL_BASED,0);
        assertThat(settings.list(admin).getFirst().defaultMode()).isEqualTo(Mode.CHANNEL_BASED);
        assertThat(jdbc.queryForObject("SELECT delivery_status FROM messages WHERE case_id=?",String.class,closed)).isEqualTo("FAILED");
    }
    @Test void genuinelyPendingDeliveryBlocksAdoptionAndLeavesConfigurationUnchanged(){
        UUID open=active(channel,"root");
        jdbc.update("INSERT INTO messages(case_id,kind,author_user_id,body,inbound,delivery_status,correlation_id) VALUES (?,'SUPPORT',?,'Pending answer',false,'QUEUED','pending-test')",open,user);
        assertThatThrownBy(()->settings.setDefault(admin,integration,Mode.CHANNEL_BASED,0))
            .isInstanceOfSatisfying(ApiProblemException.class,e->assertThat(e.code()).isEqualTo(com.unifiedsupportinbox.ApiProblemCode.TEAMS_CONVERSATION_MODE_DELIVERY_PENDING));
        assertThat(settings.list(admin).getFirst().defaultMode()).isEqualTo(Mode.THREAD_BASED);
    }
    @Test void explicitThreadOverrideIsExcludedFromTheDefaultAdoptionConflictCheck(){
        settings.setChannel(admin,channel,Selection.THREAD_BASED,0);active(channel,"a");active(channel,"b");
        var state=settings.setDefault(admin,integration,Mode.CHANNEL_BASED,1);
        assertThat(state.channels().stream().filter(c->c.channelId().equals(channel)).findFirst().orElseThrow().effectiveMode()).isEqualTo(Mode.THREAD_BASED);
        assertThat(state.channels().stream().filter(c->c.channelId().equals(other)).findFirst().orElseThrow().effectiveMode()).isEqualTo(Mode.CHANNEL_BASED);
    }
    @Test void activeChannelCaseMustFinishBeforeReturningToThreadsAndRevisionConflictsRemain(){
        settings.setDefault(admin,integration,Mode.CHANNEL_BASED,0);active(channel,null);
        assertThatThrownBy(()->settings.setDefault(admin,integration,Mode.THREAD_BASED,1)).hasMessageContaining("ACTIVE_CHANNEL_CASE");
        assertThatThrownBy(()->settings.setChannel(admin,channel,Selection.THREAD_BASED,0)).isInstanceOf(ApiProblemException.class).hasMessageContaining("changed");
        assertThat(settings.list(admin).getFirst().revision()).isEqualTo(1);
    }
    @Test void permissionsAndProviderAndContextBoundariesAreEnforced(){
        var ordinary=new UsernamePasswordAuthenticationToken(user.toString(),"",List.of());
        assertThatThrownBy(()->settings.list(ordinary)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(()->settings.setDefault(ordinary,integration,Mode.CHANNEL_BASED,0)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(()->settings.setChannel(ordinary,channel,Selection.CHANNEL_BASED,0)).isInstanceOf(ApiProblemException.class);
        jdbc.update("UPDATE channels SET metadata_json='{}'::jsonb WHERE id=?",channel);
        assertThatThrownBy(()->settings.setChannel(admin,channel,Selection.CHANNEL_BASED,0)).hasMessageContaining("standard Teams");
        jdbc.update("UPDATE integrations SET provider='SLACK' WHERE id=?",integration);
        assertThatThrownBy(()->settings.setDefault(admin,integration,Mode.CHANNEL_BASED,0)).hasMessageContaining("not found");
    }
    @Test void concurrentAdminChangesHaveOneRevisionWinner() throws Exception {
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var start=new java.util.concurrent.CountDownLatch(1);var successes=new java.util.concurrent.atomic.AtomicInteger();var conflicts=new java.util.concurrent.atomic.AtomicInteger();
            var tasks=new ArrayList<java.util.concurrent.Future<?>>();
            for(UUID ch:List.of(channel,other))tasks.add(pool.submit(()->{try{start.await();settings.setChannel(admin,ch,Selection.CHANNEL_BASED,0);successes.incrementAndGet();}catch(ApiProblemException conflict){conflicts.incrementAndGet();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new RuntimeException(interrupted);}}));
            start.countDown();for(var task:tasks)task.get(15,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(successes.get()).isEqualTo(1);assertThat(conflicts.get()).isEqualTo(1);
        }
    }
}
