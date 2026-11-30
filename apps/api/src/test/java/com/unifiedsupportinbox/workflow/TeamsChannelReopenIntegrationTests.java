package com.unifiedsupportinbox.workflow;

import static org.assertj.core.api.Assertions.*;
import com.unifiedsupportinbox.*;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;

@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = "usi.readstate.snooze-worker.enabled=false")
@ActiveProfiles("test")
class TeamsChannelReopenIntegrationTests {
    static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES=TestInfrastructure.postgres();
    @DynamicPropertySource static void infrastructure(DynamicPropertyRegistry r){POSTGRES.start();r.add("spring.datasource.url",POSTGRES::getJdbcUrl);r.add("spring.datasource.username",POSTGRES::getUsername);r.add("spring.datasource.password",POSTGRES::getPassword);r.add("spring.datasource.driver-class-name",POSTGRES::getDriverClassName);r.add("spring.flyway.enabled",()->true);r.add("spring.jpa.hibernate.ddl-auto",()->"validate");}
    @Autowired JdbcTemplate jdbc;
    @Autowired CaseReopenService reopen;
    @Autowired com.unifiedsupportinbox.sla.CaseSlaInitializer sla;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    UUID integration,channel,admin,old,customer;
    @BeforeEach void reset(){
        TestInfrastructure.resetPostgres(POSTGRES);
        admin=jdbc.queryForObject("INSERT INTO users(email,display_name,role,active) VALUES ('reopen-mode@example.test','Admin','ADMIN',true) RETURNING id",UUID.class);
        customer=jdbc.queryForObject("INSERT INTO customers(name) VALUES ('Reopen customer') RETURNING id",UUID.class);
        integration=jdbc.queryForObject("INSERT INTO integrations(provider,display_name,config_json) VALUES ('TEAMS','Teams','{\"teamsConversationMode\":\"CHANNEL_BASED\"}'::jsonb) RETURNING id",UUID.class);
        channel=jdbc.queryForObject("INSERT INTO channels(integration_id,external_channel_id,name,grouping_strategy,metadata_json) VALUES (?,'channel','Channel','TEAMS_ROOT_REPLIES','{\"teamsContextType\":\"standardChannel\"}'::jsonb) RETURNING id",UUID.class,integration);
        old=jdbc.queryForObject("INSERT INTO cases(customer_id,integration_id,channel_id,provider,external_conversation_id,external_thread_key,status,resolved_at,resolution_category,teams_conversation_mode) VALUES (?,?,?,'TEAMS','channel','old-root','RESOLVED',CURRENT_TIMESTAMP,'SOLVED','THREAD_BASED') RETURNING id",UUID.class,customer,integration,channel);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(s->sla.initialize(old,java.time.Instant.now(),java.time.Instant.now()));
    }
    @Test void adminReopenCannotCreateASecondActiveCaseForAnExistingChannelGeneration(){
        UUID active=jdbc.queryForObject("INSERT INTO cases(customer_id,integration_id,channel_id,provider,external_conversation_id,teams_conversation_mode) VALUES (?,?,?,'TEAMS','channel','CHANNEL_BASED') RETURNING id",UUID.class,customer,integration,channel);
        var result=reopen.reopen(old,admin,"reopen-channel","reopen-test");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases WHERE channel_id=? AND status NOT IN ('RESOLVED','IGNORED')",Integer.class,channel)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM cases WHERE id=?",String.class,old)).isEqualTo("RESOLVED");
        assertThat(result.body().path("caseId").asText()).isEqualTo(active.toString());
    }
}
