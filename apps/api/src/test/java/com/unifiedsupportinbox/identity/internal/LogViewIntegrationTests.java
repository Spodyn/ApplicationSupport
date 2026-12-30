package com.unifiedsupportinbox.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.audit.AppLog;
import com.unifiedsupportinbox.identity.UserRole;
import com.unifiedsupportinbox.testing.PersistenceFixtures;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** DEC-LOG-VIEWS-001 through real HTTP: who changed what, sign-ins, work on Cases and refused requests. */
@Tag("integration")
class LogViewIntegrationTests {
    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PASSWORD = "test-only-owner-credential";
    private static final String LOGS = "/api/v1/admin/logs";
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private Browser admin;

    @BeforeAll static void start() {
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0", "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(), "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(), "--spring.flyway.enabled=true",
                "--spring.jpa.hibernate.ddl-auto=validate");
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll static void stop() {
        if (context != null) context.close();
        POSTGRES.stop();
    }

    @BeforeEach void people() throws Exception {
        jdbc.execute("TRUNCATE cases, audit_events, app_log_events, authentication_abuse_budgets CASCADE");
        jdbc.update("DELETE FROM spring_session");
        jdbc.update("UPDATE organization_settings SET organization_name = 'Before', two_factor_policy = 'OFF', updated_by = NULL");
        jdbc.update("DELETE FROM users WHERE email LIKE '%@example.test'");
        user("admin@example.test", UserRole.ADMIN);
        user("agent@example.test", UserRole.USER);
        admin = new Browser();
        assertThat(admin.login("admin@example.test", null).statusCode()).isEqualTo(200);
    }

    @Test void aSettingsChangeSaysWhoChangedItFromWhatToWhat() throws Exception {
        var saved = admin.send("PUT", "/api/v1/admin/settings/general", "{\"organizationName\":\"After\",\"interfaceLanguage\":\"pl\",\"compactMode\":false}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);

        var entry = logs("kind=AUDIT&action=GENERAL_SETTINGS_UPDATED").path("items").path(0);
        assertThat(entry.path("actorEmail").asString()).isEqualTo("admin@example.test");
        assertThat(entry.path("occurredAt").asString()).endsWith("Z");
        var changes = JSON.readTree(entry.path("metadataJson").asString()).path("changes");
        assertThat(changes).as(changes.toString()).hasSize(1);
        assertThat(changes.path(0).path("field").asString()).endsWith("organizationName");
        assertThat(changes.path(0).path("before").asString()).isEqualTo("Before");
        assertThat(changes.path(0).path("after").asString()).isEqualTo("After");
        assertThat(logs("kind=APP&action=GENERAL_SETTINGS_UPDATED").path("items")).isEmpty();
    }

    @Test void aPasswordIsOnlyNamedAsChanged() throws Exception {
        long version = jdbc.queryForObject("SELECT version FROM mail_settings ORDER BY 1 LIMIT 1", Long.class);
        var saved = admin.send("PUT", "/api/v1/admin/mail/settings", """
                {"enabled":false,"host":"mail.example.test","port":587,"security":"STARTTLS","username":"sender","password":"test-only-hidden-value",
                 "fromAddress":"help@example.test","version":%d}""".formatted(version));
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        String entry = logs("kind=AUDIT&action=MAIL_SETTINGS_UPDATED").toString();
        assertThat(entry).contains("mail.example.test", "passwordConfigured").doesNotContain("test-only-hidden-value");
    }

    @Test void signInsAreRecordedButATypedUnknownAddressIsNot() throws Exception {
        new Browser().send("POST", "/api/v1/auth/login", "{\"email\":\"agent@example.test\",\"password\":\"wrong-password-value\"}");
        new Browser().send("POST", "/api/v1/auth/login", "{\"email\":\"typed-by-mistake@example.test\",\"password\":\"wrong-password-value\"}");
        assertThat(admin.send("POST", "/api/v1/auth/logout", null).statusCode()).isEqualTo(204);
        admin.login("admin@example.test", null);

        var failed = logs("kind=AUDIT&errorsOnly=true").path("items");
        assertThat(failed).hasSize(1);
        assertThat(failed.path(0).path("action").asString()).isEqualTo("USER_SIGN_IN_FAILED");
        assertThat(failed.path(0).path("subject").asString()).isEqualTo("agent@example.test");
        assertThat(logs("kind=AUDIT&action=USER_SIGNED_OUT").path("items")).hasSize(1);
        assertThat(logs("kind=AUDIT&action=USER_SIGNED_IN").path("items")).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE audit_events::text LIKE '%mistake%'", Integer.class)).isZero();
    }

    @Test void workAndErrorsAreInAppLogsForAHundredDays() throws Exception {
        var agent = new Browser();
        agent.login("agent@example.test", null);
        UUID caseId = caseOf(new PersistenceFixtures(jdbc));
        String reference = jdbc.queryForObject("SELECT reference FROM cases WHERE id = ?", String.class, caseId);
        var claimed = agent.send("POST", "/api/v1/cases/" + caseId + "/claim", "{\"version\":0}", "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(claimed.statusCode()).as(claimed.body()).isBetween(200, 204);
        assertThat(agent.send("GET", LOGS + "?kind=APP", null).statusCode()).isEqualTo(403);

        var page = logs("kind=APP&person=agent@example.test").path("items");
        assertThat(page.findValuesAsString("action")).contains("REQUEST_FAILED").anyMatch(action -> action.contains("CLAIM"));
        var refused = logs("kind=APP&errorsOnly=true").path("items").path(0);
        assertThat(refused.path("httpStatus").asInt()).isEqualTo(403);
        assertThat(refused.path("errorCode").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(logs("kind=APP&search=" + reference).path("items").findValuesAsString("caseReference")).containsOnly(reference);
        assertThat(logs("kind=AUDIT&search=" + reference).path("items")).isEmpty();
        var options = JSON.readTree(admin.send("GET", LOGS + "/options?kind=APP", null).body());
        assertThat(options.path("people").toString()).contains("agent@example.test");

        jdbc.update("UPDATE app_log_events SET occurred_at = now() - interval '101 days'");
        assertThat(logs("kind=APP&errorsOnly=true").path("items")).isEmpty();
        ReflectionTestUtils.invokeMethod(context.getBean(AppLog.class), "removeExpired");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_log_events", Integer.class)).isZero();
    }

    @Test void pagesContinueWhereTheyStoppedAndTheConsoleStaysWithTheOwner() throws Exception {
        AppLog log = context.getBean(AppLog.class);
        for (int i = 0; i < 5; i++) {
            log.append(new AppLog.Entry(null, "MESSAGE_DELIVERY_FAILED", "MESSAGE", UUID.randomUUID(), null, true, "E" + i, null, null, Map.of("body", "hidden")));
        }
        var first = logs("kind=APP&action=MESSAGE_DELIVERY_FAILED&limit=3");
        var second = logs("kind=APP&action=MESSAGE_DELIVERY_FAILED&limit=3&cursor=" + first.path("nextCursor").asString());
        assertThat(first.path("items").findValuesAsString("errorCode")).containsExactly("E4", "E3", "E2");
        assertThat(second.path("items").findValuesAsString("errorCode")).containsExactly("E1", "E0");
        assertThat(second.path("nextCursor").isNull()).isTrue();
        assertThat(first.toString()).doesNotContain("hidden");

        jdbc.update("INSERT INTO audit_events (actor_type, action, entity_type, entity_id, correlation_id, metadata_json) VALUES ('SYSTEM', 'PLATFORM_ENVIRONMENT_DELETED', 'PLATFORM_ENVIRONMENT', ?, 'test', '{\"slug\":\"other\"}')", UUID.randomUUID());
        assertThat(logs("kind=AUDIT").toString()).doesNotContain("PLATFORM_");
        assertThat(admin.send("GET", LOGS + "/options?kind=AUDIT", null).body()).doesNotContain("PLATFORM_");
        jdbc.update("UPDATE users SET role = 'SUPERADMIN' WHERE email = 'admin@example.test'");
        assertThat(logs("kind=AUDIT").toString()).contains("PLATFORM_ENVIRONMENT_DELETED");
        for (String method : new String[] {"DELETE", "PUT", "POST"}) {
            assertThat(admin.send(method, LOGS, "{}").statusCode()).as(method).isGreaterThanOrEqualTo(400);
        }
    }

    private JsonNode logs(String query) throws Exception {
        var response = admin.send("GET", LOGS + "?" + query, null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static UUID caseOf(PersistenceFixtures data) {
        return jdbc.queryForObject("""
                INSERT INTO cases (customer_id, integration_id, channel_id, provider, external_conversation_id, external_thread_key, status)
                VALUES (?, ?, ?, 'SLACK', ?, ?, 'NEW') RETURNING id
                """, UUID.class, data.customer().id(), data.integration().id(), data.channel().id(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    private static UUID user(String email, UserRole role) {
        UUID id = jdbc.queryForObject("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Person', ?, ?, TRUE) RETURNING id",
                UUID.class, email, context.getBean("bootstrapAdminPasswordEncoder", PasswordEncoder.class).encode(PASSWORD), role.name());
        if (role.administrator()) {
            for (String permission : PermissionCatalog.ALL) jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, ?)", id, permission);
        }
        return id;
    }

    private static final class Browser {
        private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> login(String email, String code) throws Exception {
            return send("POST", "/api/v1/auth/login", "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\""
                    + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}");
        }

        HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
            http.send(HttpRequest.newBuilder(origin.resolve("/api/v1/auth/me")).build(), HttpResponse.BodyHandlers.discarding());
            String csrf = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .map(HttpCookie::getValue).findFirst().orElse("");
            var request = HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "application/json").header("X-XSRF-TOKEN", csrf)
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            if (headers.length > 0) request.headers(headers);
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
