package com.unifiedsupportinbox.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.identity.UserRole;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** DEC-PLATFORM-001 through real HTTP: two-factor sign-in, the owner's console, the server agent and provisioning. */
@Tag("integration")
class PlatformIntegrationTests {
    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PASSWORD = "test-only-owner-credential";
    private static final String POLICY = "/api/v1/admin/settings/two-factor-policy";
    private static final String SETUP = "/api/v1/users/me/two-factor/setup";
    private static final String AGENT_TOKEN = "test-only-agent-token-0123456789abcdef";
    private static final String PROVISIONING_TOKEN = "test-only-provisioning-token-0123456789";
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private Browser owner;
    private UUID ownerId;

    @BeforeAll static void start() {
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0", "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(), "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(), "--spring.flyway.enabled=true",
                "--spring.jpa.hibernate.ddl-auto=validate", "--usi.platform.enabled=true", "--usi.platform.owner-email=owner@example.test",
                "--usi.platform.deletion-email=confirm@example.test",
                "--usi.platform.agent-token=" + AGENT_TOKEN, "--usi.provisioning.token=" + PROVISIONING_TOKEN);
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll static void stop() {
        if (context != null) context.close();
        POSTGRES.stop();
    }

    @BeforeEach void owner() throws Exception {
        jdbc.execute("TRUNCATE platform_environments, platform_agent_state, authentication_abuse_budgets CASCADE");
        jdbc.update("DELETE FROM mail_deliveries");
        jdbc.update("UPDATE mail_settings SET enabled = FALSE, password_ciphertext = NULL");
        jdbc.update("DELETE FROM spring_session");
        jdbc.update("UPDATE organization_settings SET two_factor_policy = 'OFF', updated_by = NULL");
        jdbc.update("DELETE FROM direct_conversations");
        jdbc.update("DELETE FROM users");
        ownerId = user("owner@example.test", UserRole.ADMIN);
        context.getBean(PlatformOperators.class).run(new DefaultApplicationArguments());
        owner = new Browser();
    }

    @Test void theOwnerNeedsTwoFactorSignInAndACodeWorksOnce() throws Exception {
        assertThat(setupRequired(owner.login("owner@example.test", null))).as("a superadmin always needs the second step").isTrue();
        assertThat(owner.send("GET", "/api/v1/platform/environments", null).statusCode()).isEqualTo(403);

        byte[] secret = enableTwoFactor(owner);
        assertThat(jdbc.queryForObject("SELECT secret FROM user_two_factor", byte[].class)).isNotEqualTo(secret);
        assertThat(owner.send("GET", "/api/v1/platform/environments", null).statusCode()).isEqualTo(200);

        var second = new Browser();
        var refused = second.login("owner@example.test", null);
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(JSON.readTree(refused.body()).path("code").asString()).isEqualTo("TWO_FACTOR_REQUIRED");
        assertThat(second.login("owner@example.test", "000000").statusCode()).isEqualTo(401);
        // The code that confirmed the setup is spent, so it cannot be replayed at sign-in.
        String next = Totp.code(secret, Totp.step(Instant.now()) + 1);
        assertThat(permissions(second.login("owner@example.test", next))).contains("platform_operator");
        assertThat(new Browser().login("owner@example.test", next).statusCode()).isEqualTo(401);
    }

    @Test void aWrongPasswordNeverRevealsTwoFactorAndOldRecoveryCodesAreRefused() throws Exception {
        owner.login("owner@example.test", null);
        enableTwoFactor(owner);
        assertThat(new Browser().login("owner@example.test", "aaaaaaaa-bbbbbbbb").statusCode()).isEqualTo(401);
        var browser = new Browser();
        var wrong = browser.send("POST", "/api/v1/auth/login", "{\"email\":\"owner@example.test\",\"password\":\"wrong-password-value\"}");
        assertThat(code(wrong)).isEqualTo("AUTHENTICATION_REQUIRED");
    }

    @Test void aRequiredSecondStepCannotBeSkippedAfterTheNextSignIn() throws Exception {
        user("agent@example.test", UserRole.USER);
        user("admin@example.test", UserRole.ADMIN);
        var admin = new Browser();
        var agent = new Browser();
        admin.login("admin@example.test", null);
        agent.login("agent@example.test", null);
        assertThat(agent.send("PUT", POLICY, "{\"policy\":\"OFF\"}").statusCode()).isEqualTo(403);
        assertThat(admin.send("PUT", POLICY, "{\"policy\":\"SOMETIMES\"}").statusCode()).isEqualTo(400);
        var saved = admin.send("PUT", POLICY, "{\"policy\":\"ADMINS\"}");
        assertThat(JSON.readTree(saved.body()).path("twoFactorPolicy").asString()).as(saved.body()).isEqualTo("ADMINS");

        assertThat(admin.send("GET", "/api/v1/cases", null).statusCode()).as("work in progress is not interrupted").isEqualTo(200);
        assertThat(setupRequired(new Browser().login("agent@example.test", null))).as("only administrators").isFalse();
        var next = new Browser();
        var session = next.login("admin@example.test", null);
        assertThat(setupRequired(session)).isTrue();
        assertThat(permissions(session)).isEqualTo("[]");
        assertThat(setupRequired(next.send("GET", "/api/v1/auth/me", null))).isTrue();
        for (String path : new String[] {"/api/v1/cases", "/api/v1/admin/settings", "/api/v1/admin/users", "/ws", "/api/v1/users/me/two-factor/disable"}) {
            assertThat(code(next.send("GET", path, null))).as(path).isEqualTo("TWO_FACTOR_SETUP_REQUIRED");
        }
        assertThat(code(next.send("PUT", POLICY, "{\"policy\":\"OFF\"}"))).isEqualTo("TWO_FACTOR_SETUP_REQUIRED");

        byte[] secret = decode(JSON.readTree(next.send("POST", SETUP, null).body()).path("secret").asString());
        String now = Totp.code(secret, Totp.step(Instant.now()));
        assertThat(code(confirm(next, "wrong-password-value", now))).isEqualTo("PASSWORD_INCORRECT");
        assertThat(code(confirm(next, PASSWORD, "000000"))).isEqualTo("TWO_FACTOR_CODE_INVALID");
        assertThat(confirm(next, PASSWORD, now).statusCode()).isEqualTo(204);
        var ready = next.send("GET", "/api/v1/auth/me", null);
        assertThat(setupRequired(ready)).isFalse();
        assertThat(permissions(ready)).contains("manage_users");
        assertThat(next.send("GET", "/api/v1/cases", null).statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(next.send("GET", "/api/v1/users/me/two-factor", null).body()).path("required").asBoolean()).isTrue();
        assertThat(next.send("POST", "/api/v1/users/me/two-factor/disable", "{\"password\":\"" + PASSWORD + "\",\"code\":\""
                + Totp.code(secret, Totp.step(Instant.now()) + 1) + "\"}").statusCode()).as("required").isEqualTo(409);

        next.send("PUT", POLICY, "{\"policy\":\"EVERYONE\"}");
        var waiting = new Browser();
        assertThat(setupRequired(waiting.login("agent@example.test", null))).isTrue();
        next.send("PUT", POLICY, "{\"policy\":\"OFF\"}");
        assertThat(waiting.send("GET", "/api/v1/cases", null).statusCode()).as("no longer required").isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'TWO_FACTOR_POLICY_UPDATED'", Integer.class)).isGreaterThanOrEqualTo(3);
    }

    @Test void anotherAdministratorCannotTakeOverTheOwner() throws Exception {
        user("admin@example.test", UserRole.ADMIN);
        var admin = new Browser();
        assertThat(permissions(admin.login("admin@example.test", null))).contains("manage_users").doesNotContain("platform_operator", "platform_operator_setup");
        for (String[] call : new String[][] {
                {"POST", "/api/v1/admin/users/" + ownerId + "/password-reset"}, {"POST", "/api/v1/admin/users/" + ownerId + "/invitation"},
                {"PATCH", "/api/v1/admin/users/" + ownerId + "/deactivate"}, {"DELETE", "/api/v1/admin/users/" + ownerId},
                {"DELETE", "/api/v1/admin/users/" + ownerId + "/two-factor"}, {"GET", "/api/v1/platform/environments"}}) {
            assertThat(admin.send(call[0], call[1], call[0].equals("GET") ? null : "{}").statusCode()).as(call[1]).isEqualTo(403);
        }
        assertThat(admin.send("PUT", "/api/v1/users/" + ownerId + "/permissions", "{\"permissions\":[]}").statusCode()).isEqualTo(403);
        assertThat(admin.send("PUT", "/api/v1/admin/users/" + ownerId,
                "{\"fullName\":\"X\",\"email\":\"taken@example.test\",\"role\":\"USER\",\"active\":true,\"permissions\":[]}").statusCode()).isEqualTo(403);
        // Later configuration changes do not appoint anybody else.
        jdbc.update("UPDATE users SET email = 'former@example.test' WHERE id = ?", ownerId);
        jdbc.update("UPDATE users SET email = 'owner@example.test' WHERE email = 'admin@example.test'");
        context.getBean(PlatformOperators.class).run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForList("SELECT id FROM users WHERE role = 'SUPERADMIN'", UUID.class)).containsExactly(ownerId);
    }

    @Test void anEnvironmentIsInstalledUpdatedAndRolledBackByTheAgentAndTheLinkIsShownOnce() throws Exception {
        owner.login("owner@example.test", null);
        enableTwoFactor(owner);
        String company = "{\"name\":\"Firma Testowa\",\"slug\":\"firma-testowa\",\"adminEmail\":\"Szef@Firma.example\",\"adminName\":\"Szef\"}";
        assertThat(owner.send("POST", "/api/v1/platform/environments", company).statusCode()).as("no agent yet").isEqualTo(409);

        assertThat(agent("heartbeat", "{\"releases\":[\"v1\"],\"environments\":[]}").statusCode()).isEqualTo(204);
        var created = owner.send("POST", "/api/v1/platform/environments", company);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String id = JSON.readTree(created.body()).path("id").asString();
        assertThat(JSON.readTree(created.body()).path("url").asString()).isEqualTo("http://firma-testowa.localhost:8201");
        assertThat(owner.send("POST", "/api/v1/platform/environments", company).statusCode()).as("address taken").isEqualTo(409);

        JsonNode install = claim();
        assertThat(install.path("kind").asString()).isEqualTo("CREATE");
        assertThat(install.path("payload").path("release").asString()).isEqualTo("v1");
        assertThat(agent("jobs/claim", "").statusCode()).as("one job per environment").isEqualTo(204);
        assertThat(agent("jobs/" + install.path("jobId").asString() + "/progress",
                "{\"claimToken\":\"" + install.path("claimToken").asString() + "\",\"step\":\"START_DATABASE\"}").statusCode()).isEqualTo(204);
        finish(install, ",\"succeeded\":true");
        JsonNode invite = claim();
        assertThat(invite.path("kind").asString()).isEqualTo("INVITE_ADMIN");
        assertThat(invite.path("payload").path("email").asString()).isEqualTo("szef@firma.example");
        finish(invite, ",\"succeeded\":true,\"activationToken\":\"one-time-value\",\"activationExpiresAt\":\"" + Instant.now().plusSeconds(3600) + "\"");

        var overview = owner.send("GET", "/api/v1/platform/environments", null).body();
        assertThat(overview).contains("\"state\":\"RUNNING\"", "\"linkReady\":true").doesNotContain("one-time-value");
        String link = "/api/v1/platform/environments/" + id + "/admins/link";
        var shown = owner.send("POST", link, "{\"email\":\"szef@firma.example\"}");
        assertThat(JSON.readTree(shown.body()).path("url").asString()).isEqualTo("http://firma-testowa.localhost:8201/activate#invitation=one-time-value");
        assertThat(owner.send("POST", link, "{\"email\":\"szef@firma.example\"}").statusCode()).isEqualTo(404);

        String commands = "/api/v1/platform/environments/" + id + "/commands";
        assertThat(owner.send("POST", commands, "{\"command\":\"UPDATE\"}").statusCode()).as("nothing newer").isEqualTo(409);
        agent("heartbeat", "{\"releases\":[\"v2\",\"v1\"],\"environments\":[{\"slug\":\"firma-testowa\",\"healthy\":true,\"activeUsers\":3,\"connectedProviders\":1}]}");
        assertThat(owner.send("POST", commands, "{\"command\":\"UPDATE\"}").statusCode()).isEqualTo(200);
        assertThat(owner.send("POST", commands, "{\"command\":\"STOP\"}").statusCode()).as("busy").isEqualTo(409);
        JsonNode failed = claim();
        finish(failed, ",\"succeeded\":false,\"errorCode\":\"NEW_VERSION_UNHEALTHY\"");
        var afterFailure = JSON.readTree(owner.send("GET", "/api/v1/platform/environments", null).body()).path("environments").get(0);
        assertThat(afterFailure.path("release").asString()).isEqualTo("v1");
        assertThat(afterFailure.path("state").asString()).isEqualTo("RUNNING");
        assertThat(afterFailure.path("activeUsers").asInt()).isEqualTo(3);
        assertThat(afterFailure.path("aiCostMicroUsd").isNull()).as("a version that does not count AI yet").isTrue();
        assertThat(afterFailure.path("job").path("errorCode").asString()).isEqualTo("NEW_VERSION_UNHEALTHY");

        owner.send("POST", commands, "{\"command\":\"UPDATE\"}");
        finish(claim(), ",\"succeeded\":true");
        owner.send("POST", commands, "{\"command\":\"ROLLBACK\"}");
        JsonNode rollback = claim();
        assertThat(rollback.path("payload").path("release").asString()).isEqualTo("v1");
        finish(rollback, ",\"succeeded\":true");
        var afterRollback = JSON.readTree(owner.send("GET", "/api/v1/platform/environments", null).body()).path("environments").get(0);
        assertThat(afterRollback.path("release").asString()).isEqualTo("v1");
        assertThat(afterRollback.path("previousRelease").asString()).isEqualTo("v2");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE entity_type = 'PLATFORM_ENVIRONMENT'", Integer.class)).isGreaterThanOrEqualTo(5);
    }

    @Test void anAbandonedJobIsTakenOverAndItsFormerOwnerIsRefused() throws Exception {
        agent("heartbeat", "{\"releases\":[\"v1\"],\"environments\":[]}");
        owner.login("owner@example.test", null);
        enableTwoFactor(owner);
        owner.send("POST", "/api/v1/platform/environments", "{\"name\":\"A\",\"slug\":\"abc\",\"adminEmail\":\"a@b.example\",\"adminName\":\"A\"}");
        JsonNode first = claim();
        jdbc.update("UPDATE platform_jobs SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE status = 'RUNNING'");
        JsonNode second = claim();
        assertThat(second.path("jobId")).isEqualTo(first.path("jobId"));
        assertThat(agent("jobs/" + first.path("jobId").asString() + "/finish",
                "{\"claimToken\":\"" + first.path("claimToken").asString() + "\",\"succeeded\":true}").statusCode()).isEqualTo(409);
    }

    @Test void aRepeatedInstallationInvitesTheAdministratorAgainAndBackupsAreRequestedDaily() throws Exception {
        agent("heartbeat", "{\"releases\":[\"v1\"],\"environments\":[]}");
        owner.login("owner@example.test", null);
        enableTwoFactor(owner);
        String id = JSON.readTree(owner.send("POST", "/api/v1/platform/environments",
                "{\"name\":\"A\",\"slug\":\"abc\",\"adminEmail\":\"a@b.example\",\"adminName\":\"A\"}").body()).path("id").asString();
        finish(claim(), ",\"succeeded\":false,\"errorCode\":\"SERVICES_FAILED\"");
        finish(claim(), ",\"succeeded\":false,\"errorCode\":\"ENVIRONMENT_NOT_RUNNING\"");
        assertThat(owner.send("POST", "/api/v1/platform/environments/" + id + "/commands", "{\"command\":\"START\"}").statusCode()).isEqualTo(200);
        JsonNode install = claim();
        assertThat(install.path("kind").asString()).isEqualTo("CREATE");
        finish(install, ",\"succeeded\":true");
        JsonNode invite = claim();
        assertThat(invite.path("kind").asString()).isEqualTo("INVITE_ADMIN");
        finish(invite, ",\"succeeded\":true,\"activationToken\":\"one-time-value\",\"activationExpiresAt\":\"" + Instant.now().plusSeconds(3600) + "\"");

        Object platform = context.getBean("platformService");
        ReflectionTestUtils.invokeMethod(platform, "requestDueBackups");
        assertThat(agent("jobs/claim", "").statusCode()).as("installed today").isEqualTo(204);
        jdbc.update("UPDATE platform_environments SET created_at = CURRENT_TIMESTAMP - INTERVAL '25 hours'");
        ReflectionTestUtils.invokeMethod(platform, "requestDueBackups");
        ReflectionTestUtils.invokeMethod(platform, "requestDueBackups");
        JsonNode backup = claim();
        assertThat(backup.path("kind").asString()).isEqualTo("BACKUP");
        finish(backup, ",\"succeeded\":false,\"errorCode\":\"BACKUP_FAILED\"");
        ReflectionTestUtils.invokeMethod(platform, "requestDueBackups");
        assertThat(agent("jobs/claim", "").statusCode()).as("an hour between attempts").isEqualTo(204);
    }

    @Test void aCompanyTheServerDoesNotKnowStopsLookingHealthy() throws Exception {
        jdbc.update("""
                INSERT INTO platform_environments (slug, name, port, public_url, state, healthy, created_at, observed_at) VALUES
                    ('gone', 'Gone', 8201, 'http://gone.localhost:8201', 'RUNNING', TRUE, now() - interval '2 days', now() - interval '6 minutes'),
                    ('fresh', 'Fresh', 8202, 'http://fresh.localhost:8202', 'RUNNING', NULL, now(), NULL)
                """);
        agent("heartbeat", "{\"releases\":[\"v1\"],\"environments\":[]}");
        assertThat(jdbc.queryForObject("SELECT healthy FROM platform_environments WHERE slug = 'gone'", Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT healthy FROM platform_environments WHERE slug = 'fresh'", Boolean.class)).isNull();
    }

    @Test void aSuperadminEntersACompanyOnceWithAFreshCodeAndLeavesATrace() throws Exception {
        owner.login("owner@example.test", null);
        byte[] secret = enableTwoFactor(owner);
        jdbc.update("INSERT INTO platform_environments (slug, name, port, public_url, state) VALUES ('acme', 'Acme', 8201, 'http://acme.localhost:8201', 'RUNNING')");
        String id = jdbc.queryForObject("SELECT id::text FROM platform_environments", String.class);
        String path = "/api/v1/platform/environments/" + id + "/entry";
        assertThat(owner.send("POST", path, "{\"twoFactorCode\":\"000000\"}").statusCode()).as("a code is needed").isNotEqualTo(202);
        assertThat(agent("jobs/claim", "").statusCode()).isEqualTo(204);
        String fresh = "{\"twoFactorCode\":\"" + Totp.code(secret, Totp.step(Instant.now()) + 1) + "\"}";
        assertThat(owner.send("POST", path, fresh).statusCode()).isEqualTo(202);
        assertThat(owner.send("POST", path + "/link", null).statusCode()).as("still being prepared").isEqualTo(204);

        JsonNode work = claim();
        assertThat(work.path("kind").asString()).isEqualTo("ENTER");
        assertThat(work.path("payload").path("personId").asString()).isEqualTo(ownerId.toString());
        // This installation plays the company as well.
        String person = "{\"personId\":\"" + ownerId + "\",\"fullName\":\"Owner Person\"}";
        assertThat(service("/api/v1/provisioning/entry", AGENT_TOKEN, person).statusCode()).isEqualTo(401);
        var admitted = JSON.readTree(service("/api/v1/provisioning/entry", PROVISIONING_TOKEN, person).body());
        String token = admitted.path("token").asString();
        finish(work, ",\"succeeded\":true,\"activationToken\":\"" + token + "\",\"activationExpiresAt\":\"" + admitted.path("expiresAt").asString() + "\"");

        UUID other = user("second-owner@example.test", UserRole.SUPERADMIN);
        jdbc.update("UPDATE platform_environments SET entry_user_id = ?", other);
        assertThat(owner.send("POST", path + "/link", null).statusCode()).as("somebody else's link").isEqualTo(404);
        jdbc.update("UPDATE platform_environments SET entry_user_id = ?", ownerId);
        assertThat(JSON.readTree(owner.send("POST", path + "/link", null).body()).path("url").asString()).isEqualTo("http://acme.localhost:8201/entry#token=" + token);
        assertThat(owner.send("POST", path + "/link", null).statusCode()).as("shown once").isEqualTo(404);

        // An entry link is not a password link.
        assertThat(new Browser().send("POST", "/api/v1/auth/credentials/complete", "{\"token\":\"" + token + "\",\"password\":\"" + PASSWORD + "\"}").statusCode()).isNotEqualTo(204);
        var visitor = new Browser();
        var session = visitor.send("POST", "/api/v1/auth/entry", "{\"token\":\"" + token + "\"}");
        assertThat(session.statusCode()).as(session.body()).isEqualTo(200);
        assertThat(setupRequired(session)).isFalse();
        assertThat(JSON.readTree(session.body()).path("role").asString()).isEqualTo("SUPERADMIN");
        assertThat(permissions(session)).contains("manage_users", "manage_integrations");
        assertThat(new Browser().send("POST", "/api/v1/auth/entry", "{\"token\":\"" + token + "\"}").statusCode()).as("works once").isEqualTo(401);
        for (String page : new String[] {"/api/v1/cases", "/api/v1/admin/settings", "/api/v1/admin/users"}) {
            assertThat(visitor.send("GET", page, null).statusCode()).as(page).isEqualTo(200);
        }
        UUID colleague = user("person@example.test", UserRole.USER);
        assertThat(visitor.send("DELETE", "/api/v1/admin/users/" + colleague + "/two-factor", "{}").statusCode()).as("no second code of their own here").isEqualTo(204);

        String visitorEmail = "superadmin-" + ownerId + "@hdinbox.invalid";
        UUID visitorId = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, visitorEmail);
        user("admin@example.test", UserRole.ADMIN);
        var admin = new Browser();
        admin.login("admin@example.test", null);
        assertThat(admin.send("DELETE", "/api/v1/admin/users/" + visitorId, "{}").statusCode()).as("a company's administrator").isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action IN ('SUPERADMIN_ADMITTED', 'PLATFORM_ENVIRONMENT_ENTERED')", Integer.class)).isGreaterThanOrEqualTo(2);

        jdbc.update("UPDATE users SET valid_until = now() - interval '1 minute' WHERE id = ?", visitorId);
        assertThat(visitor.send("GET", "/api/v1/cases", null).statusCode()).as("the visit is over").isEqualTo(401);
        assertThat(service("/api/v1/provisioning/entry", PROVISIONING_TOKEN, person).statusCode()).as("can come back").isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, visitorEmail)).isEqualTo(1);
    }

    @Test void companiesWithoutTheirOwnServerUseTheOwnersMailUntilItIsTurnedOff() throws Exception {
        owner.login("owner@example.test", null);
        enableTwoFactor(owner);
        jdbc.update("INSERT INTO platform_environments (slug, name, port, public_url, state) VALUES ('acme', 'Acme', 8201, 'http://acme.localhost:8201', 'RUNNING')");
        String id = jdbc.queryForObject("SELECT id::text FROM platform_environments", String.class);
        jdbc.update("UPDATE mail_settings SET enabled = TRUE, host = 'smtp.example.test', port = 587, security = 'STARTTLS', from_address = 'no-reply@example.test', provided_version = NULL WHERE id = 2");
        long version = jdbc.queryForObject("SELECT version FROM mail_settings WHERE id = 2", Long.class);

        assertThat(heartbeatMail(null).isMissingNode()).as("an older company cannot take it").isTrue();
        JsonNode offered = heartbeatMail("off");
        assertThat(offered.path("version").asString()).isEqualTo("v" + version);
        assertThat(offered.path("host").asString()).isEqualTo("smtp.example.test");
        assertThat(heartbeatMail("v" + version).isMissingNode()).as("nothing to change").isTrue();
        assertThat(owner.send("GET", "/api/v1/platform/environments", null).body()).contains("\"sharedMail\":true").doesNotContain("smtp.example.test");

        String shared = "/api/v1/platform/environments/" + id + "/shared-mail";
        assertThat(owner.send("PUT", shared, "{}").statusCode()).isEqualTo(400);
        assertThat(JSON.readTree(owner.send("PUT", shared, "{\"enabled\":false}").body()).path("sharedMail").asBoolean()).isFalse();
        assertThat(heartbeatMail("v" + version).path("version").asString()).isEqualTo("off");
        assertThat(heartbeatMail("off").isMissingNode()).isTrue();

        // The same installation as a company: it takes the server over, shows no details and stops when told to.
        user("admin@example.test", UserRole.ADMIN);
        var admin = new Browser();
        admin.login("admin@example.test", null);
        String own = "/api/v1/admin/mail/settings";
        assertThat(JSON.readTree(admin.send("GET", own, null).body()).path("provided").asBoolean()).as("the owner's own console mail is not provided").isFalse();
        String server = "{\"version\":\"v7\",\"enabled\":true,\"host\":\"smtp.provided.test\",\"port\":587,\"security\":\"STARTTLS\",\"fromAddress\":\"no-reply@example.test\"}";
        assertThat(service("/api/v1/provisioning/mail", AGENT_TOKEN, server).statusCode()).isEqualTo(401);
        assertThat(service("/api/v1/provisioning/mail", PROVISIONING_TOKEN, server).statusCode()).isEqualTo(200);
        var seen = admin.send("GET", own, null).body();
        assertThat(JSON.readTree(seen).path("provided").asBoolean()).as(seen).isTrue();
        assertThat(seen).doesNotContain("smtp.provided.test");
        service("/api/v1/provisioning/admins", PROVISIONING_TOKEN, "{\"email\":\"new-admin@example.test\",\"fullName\":\"New Admin\"}");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mail_deliveries WHERE category = 'ACCOUNT'", Integer.class)).as("the invitation also goes by e-mail").isEqualTo(1);
        assertThat(service("/api/v1/provisioning/mail", PROVISIONING_TOKEN, "{\"version\":\"off\",\"enabled\":false}").statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(admin.send("GET", own, null).body()).path("provided").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT host IS NULL AND password_ciphertext IS NULL FROM mail_settings WHERE id = 2", Boolean.class)).isTrue();
    }

    private static JsonNode heartbeatMail(String has) throws Exception {
        String body = agent("heartbeat", "{\"releases\":[\"v1\"],\"environments\":[{\"slug\":\"acme\",\"healthy\":true"
                + (has == null ? "" : ",\"providedMail\":\"" + has + "\"") + "}]}").body();
        return JSON.readTree(body).path("mail").path("acme");
    }

    @Test void theOwnerSetsTheAiLimitOfACompanyAndOfTheirOwnInstallation() throws Exception {
        owner.login("owner@example.test", null);
        enableTwoFactor(owner);
        jdbc.update("INSERT INTO platform_environments (slug, name, port, public_url, state) VALUES ('acme', 'Acme', 8201, 'http://acme.localhost:8201', 'RUNNING')");
        String id = jdbc.queryForObject("SELECT id::text FROM platform_environments", String.class);
        String path = "/api/v1/platform/environments/" + id + "/ai-limit";
        var changed = JSON.readTree(owner.send("PUT", path, "{\"limitCents\":1000}").body());
        assertThat(changed.path("aiLimitCents").asInt()).isEqualTo(1000);
        for (String wrong : new String[] {"{}", "{\"limitCents\":-1}", "{\"limitCents\":100001}"}) {
            assertThat(owner.send("PUT", path, wrong).statusCode()).as(wrong).isEqualTo(400);
        }
        String seen = "{\"releases\":[\"v1\"],\"environments\":[{\"slug\":\"acme\",\"healthy\":true,\"activeUsers\":1,\"connectedProviders\":0,\"aiCostMicroUsd\":1230000}]}";
        assertThat(JSON.readTree(agent("heartbeat", seen).body()).path("aiLimits").path("acme").asInt()).isEqualTo(1000);
        assertThat(JSON.readTree(owner.send("GET", "/api/v1/platform/environments", null).body()).path("environments").get(0)
                .path("aiCostMicroUsd").asLong()).isEqualTo(1_230_000);

        var own = JSON.readTree(owner.send("PUT", "/api/v1/platform/ai-limit", "{\"limitCents\":250}").body());
        assertThat(own.path("limitCents").asInt()).isEqualTo(250);
        user("admin@example.test", UserRole.ADMIN);
        var admin = new Browser();
        admin.login("admin@example.test", null);
        assertThat(admin.send("PUT", "/api/v1/platform/ai-limit", "{\"limitCents\":9000}").statusCode()).as("a company's administrator").isEqualTo(403);
        assertThat(JSON.readTree(admin.send("GET", "/api/v1/admin/ai/settings", null).body()).path("aiLimitCents").asInt()).isEqualTo(250);

        assertThat(service("/api/v1/provisioning/ai-limit", AGENT_TOKEN, "{\"limitCents\":700}").statusCode()).isEqualTo(401);
        assertThat(service("/api/v1/provisioning/ai-limit", PROVISIONING_TOKEN, "{\"limitCents\":300}").statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT monthly_limit_cents FROM ai_settings", Integer.class)).isEqualTo(300);
    }

    @Test void serverProgramsNeedTheirOwnTokenAndProvisioningOnlyInvitesAdministrators() throws Exception {
        for (String path : new String[] {"/api/v1/platform-agent/jobs/claim", "/api/v1/provisioning/admins"}) {
            assertThat(service(path, "", "{}").statusCode()).isEqualTo(401);
            assertThat(service(path, "wrong-token-of-a-sufficient-length-000000", "{}").statusCode()).isEqualTo(401);
        }
        assertThat(service("/api/v1/provisioning/admins", AGENT_TOKEN, "{}").statusCode()).as("tokens are separate").isEqualTo(401);
        user("person@example.test", UserRole.USER);
        String body = "{\"email\":\"new-admin@example.test\",\"fullName\":\"New Admin\"}";
        var invited = service("/api/v1/provisioning/admins", PROVISIONING_TOKEN, body);
        assertThat(invited.statusCode()).as(invited.body()).isEqualTo(200);
        String token = JSON.readTree(invited.body()).path("token").asString();
        assertThat(service("/api/v1/provisioning/admins", PROVISIONING_TOKEN, body.replace("new-admin", "person")).statusCode()).isEqualTo(409);

        var admin = new Browser();
        assertThat(admin.send("POST", "/api/v1/auth/credentials/complete", "{\"token\":\"" + token + "\",\"password\":\"" + PASSWORD + "\"}").statusCode()).isEqualTo(204);
        assertThat(permissions(admin.login("new-admin@example.test", null))).contains("manage_users", "manage_integrations");
        // A new link does not lock out an administrator who already works.
        assertThat(service("/api/v1/provisioning/admins", PROVISIONING_TOKEN, body).statusCode()).isEqualTo(200);
        assertThat(new Browser().login("new-admin@example.test", null).statusCode()).isEqualTo(200);
    }

    @Test void everyoneEditsTheirOwnProfileAndColleaguesSeeItInDirectMessages() throws Exception {
        UUID personId = user("person@example.test", UserRole.USER);
        UUID colleagueId = user("colleague@example.test", UserRole.USER);
        var person = new Browser();
        person.login("person@example.test", null);
        var colleague = new Browser();
        colleague.login("colleague@example.test", null);
        String profile = "/api/v1/users/me/profile";

        assertThat(person.send("PUT", profile, "{\"firstName\":\" \",\"lastName\":\"Nowak\"}").statusCode()).isEqualTo(400);
        var saved = person.send("PUT", profile, "{\"firstName\":\" Anna  Maria \",\"lastName\":\"Nowak\",\"jobTitle\":\"Wsparcie\"}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        var read = JSON.readTree(person.send("GET", profile, null).body());
        assertThat(read.path("fullName").asString()).isEqualTo("Anna Maria Nowak");
        assertThat(read.path("firstName").asString()).isEqualTo("Anna Maria");
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?", String.class, personId)).isEqualTo("USER");

        assertThat(person.upload(profile + "/picture", "<svg/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)).statusCode()).isEqualTo(400);
        var uploaded = person.upload(profile + "/picture", ProfilePictureTests.image("png", 300, 200));
        assertThat(uploaded.statusCode()).as(uploaded.body()).isEqualTo(200);
        String url = JSON.readTree(uploaded.body()).path("pictureUrl").asString();
        assertThat(url).startsWith("/api/v1/users/" + personId + "/picture?v=");
        assertThat(JSON.readTree(person.send("GET", "/api/v1/auth/me", null).body()).path("pictureUrl").asString()).isEqualTo(url);

        var seen = JSON.readTree(colleague.send("GET", "/api/v1/direct-messages/recipients?search=Anna", null).body()).path("items").get(0);
        assertThat(seen.path("pictureUrl").asString()).isEqualTo(url);
        assertThat(seen.path("jobTitle").asString()).isEqualTo("Wsparcie");
        var conversation = colleague.send("POST", "/api/v1/direct-messages/conversations", "{\"recipientId\":\"" + personId + "\"}");
        assertThat(JSON.readTree(conversation.body()).path("recipient").path("pictureUrl").asString()).as(conversation.body()).isEqualTo(url);
        var picture = colleague.send("GET", url, null);
        assertThat(picture.statusCode()).isEqualTo(200);
        assertThat(picture.headers().firstValue("Content-Type")).contains("image/jpeg");
        assertThat(picture.headers().firstValue("Cache-Control").orElse("")).contains("private");
        assertThat(new Browser().send("GET", url, null).statusCode()).as("signed-out visitor").isEqualTo(401);
        assertThat(colleague.send("GET", "/api/v1/users/" + colleagueId + "/picture", null).statusCode()).isEqualTo(404);

        assertThat(JSON.readTree(person.send("DELETE", profile + "/picture", null).body()).path("pictureUrl").isString()).isFalse();
        assertThat(colleague.send("GET", url, null).statusCode()).isEqualTo(404);
        assertThat(jdbc.queryForList("SELECT action FROM audit_events WHERE entity_id = ? AND action LIKE 'USER_P%'", String.class, personId))
                .contains("USER_PROFILE_UPDATED", "USER_PICTURE_UPDATED", "USER_PICTURE_REMOVED");
    }

    @Test void aResetLinkLastsFiveMinutesAndAsksForTheTwoFactorCode() throws Exception {
        UUID personId = user("person@example.test", UserRole.USER);
        owner.login("owner@example.test", null);
        enableTwoFactor(owner);
        var person = new Browser();
        person.login("person@example.test", null);
        byte[] secret = enableTwoFactor(person);
        var issued = JSON.readTree(owner.send("POST", "/api/v1/admin/users/" + personId + "/password-reset", null).body());
        assertThat(Instant.parse(issued.path("expiresAt").asString())).isBefore(Instant.now().plusSeconds(301));

        String changed = PASSWORD + "-new";
        String body = "{\"token\":\"" + issued.path("token").asString() + "\",\"password\":\"" + changed + "\"%s}";
        String path = "/api/v1/auth/credentials/complete";
        var visitor = new Browser();
        assertThat(code(visitor.send("POST", path, body.formatted("")))).isEqualTo("TWO_FACTOR_REQUIRED");
        assertThat(code(visitor.send("POST", path, body.formatted(",\"twoFactorCode\":\"000000\"")))).isEqualTo("TWO_FACTOR_CODE_INVALID");
        assertThat(person.send("GET", "/api/v1/auth/me", null).statusCode()).as("nothing changed yet").isEqualTo(200);
        String next = ",\"twoFactorCode\":\"" + Totp.code(secret, Totp.step(Instant.now()) + 1) + "\"";
        assertThat(visitor.send("POST", path, body.formatted(next)).statusCode()).isEqualTo(204);
        assertThat(person.send("GET", "/api/v1/auth/me", null).statusCode()).as("other sessions end").isEqualTo(401);
        assertThat(visitor.send("POST", path, body.formatted(next)).statusCode()).as("one use").isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'USER_PASSWORD_CHANGED'", Integer.class)).isPositive();

        String expired = JSON.readTree(owner.send("POST", "/api/v1/admin/users/" + personId + "/password-reset", null).body()).path("token").asString();
        jdbc.update("UPDATE account_action_tokens SET created_at = created_at - INTERVAL '6 minutes', expires_at = expires_at - INTERVAL '6 minutes' WHERE used_at IS NULL");
        assertThat(visitor.send("POST", path, "{\"token\":\"" + expired + "\",\"password\":\"" + changed + "\"}").statusCode()).isEqualTo(400);
    }

    @Test void onlyASuperadminWithAFreshCodeAppointsAnotherAndTheLastOneStays() throws Exception {
        UUID adminId = user("admin@example.test", UserRole.ADMIN);
        UUID personId = user("person@example.test", UserRole.USER);
        var admin = new Browser();
        admin.login("admin@example.test", null);
        assertThat(admin.send("PUT", "/api/v1/admin/users/" + personId, person("SUPERADMIN", null)).statusCode()).isEqualTo(403);
        assertThat(admin.send("PUT", "/api/v1/admin/users/" + adminId, person("SUPERADMIN", null)).statusCode()).isEqualTo(403);

        owner.login("owner@example.test", null);
        byte[] secret = enableTwoFactor(owner);
        var asked = owner.send("PUT", "/api/v1/admin/users/" + personId, person("SUPERADMIN", null));
        assertThat(code(asked)).as(asked.body()).isEqualTo("TWO_FACTOR_REQUIRED");
        assertThat(code(owner.send("PUT", "/api/v1/admin/users/" + personId, person("SUPERADMIN", "000000")))).isEqualTo("TWO_FACTOR_CODE_INVALID");
        String next = Totp.code(secret, Totp.step(Instant.now()) + 1);
        assertThat(owner.send("PUT", "/api/v1/admin/users/" + personId, person("SUPERADMIN", next)).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?", String.class, personId)).isEqualTo("SUPERADMIN");

        jdbc.update("UPDATE users SET active = FALSE, email = 'former@example.test' WHERE id = ?", personId);
        jdbc.update("UPDATE user_two_factor SET last_step = 0");
        var last = owner.send("PUT", "/api/v1/admin/users/" + ownerId, person("ADMIN", Totp.code(secret, Totp.step(Instant.now()))));
        assertThat(last.statusCode()).as(last.body()).isEqualTo(409);
    }

    @Test void switchingOffSomeonesSecondStepNeedsTheAdministratorsOwnCode() throws Exception {
        UUID personId = user("person@example.test", UserRole.USER);
        owner.login("owner@example.test", null);
        byte[] secret = enableTwoFactor(owner);
        String path = "/api/v1/admin/users/" + personId + "/two-factor";
        assertThat(code(owner.send("DELETE", path, null))).isEqualTo("TWO_FACTOR_REQUIRED");
        assertThat(owner.send("DELETE", path, null, "X-Two-Factor-Code", Totp.code(secret, Totp.step(Instant.now()) + 1)).statusCode()).isEqualTo(204);
    }

    @Test void aRemovedCompanyIsRestorableAndEarlyDeletionNeedsTheEmailedCode() throws Exception {
        String path = company();
        byte[] secret = decodedSecret;
        assertThat(owner.send("POST", path + "/archive", null).statusCode()).as("name").isEqualTo(400);
        assertThat(owner.send("POST", path + "/archive", "{\"name\":\"Inna\",\"twoFactorCode\":\"000000\"}").statusCode()).isEqualTo(400);
        assertThat(code(owner.send("POST", path + "/archive", "{\"name\":\"Firma\"}"))).isEqualTo("TWO_FACTOR_REQUIRED");
        assertThat(owner.send("POST", path + "/delete", "{\"code\":\"000000\"}").statusCode()).as("not archived").isEqualTo(409);
        assertThat(archive(path, secret).statusCode()).isEqualTo(204);
        JsonNode stop = claim();
        assertThat(stop.path("kind").asString()).isEqualTo("STOP");
        finish(stop, ",\"succeeded\":true");

        JsonNode archived = only();
        assertThat(archived.path("deletionNeedsEmailCode").asBoolean()).isTrue();
        assertThat(Instant.parse(archived.path("deleteAt").asString())).isBetween(Instant.now().plus(java.time.Duration.ofDays(29)), Instant.now().plus(java.time.Duration.ofDays(31)));
        assertThat(owner.send("POST", path + "/commands", "{\"command\":\"START\"}").statusCode()).as("restore first").isEqualTo(404);

        assertThat(owner.send("POST", path + "/restore", null).statusCode()).isEqualTo(200);
        assertThat(only().hasNonNull("archivedAt")).isFalse();
        JsonNode start = claim();
        assertThat(start.path("kind").asString()).isEqualTo("START");
        finish(start, ",\"succeeded\":true");

        jdbc.update("UPDATE user_two_factor SET last_step = 0");
        archive(path, secret);
        finish(claim(), ",\"succeeded\":true");
        assertThat(owner.send("POST", path + "/deletion-code", null).statusCode()).as("mail is not configured").isEqualTo(409);
        jdbc.update("UPDATE mail_settings SET enabled = TRUE, host = 'mail.example.test', from_address = 'no-reply@example.test' WHERE id = 1");
        assertThat(owner.send("POST", path + "/deletion-code", null).statusCode()).as("the company's own mail does not count").isEqualTo(409);
        jdbc.update("UPDATE mail_settings SET enabled = TRUE, host = 'mail.example.test', from_address = 'no-reply@example.test' WHERE id = 2");
        var sent = owner.send("POST", path + "/deletion-code", null);
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        assertThat(sent.body()).doesNotContain("confirm@example.test");
        assertThat(jdbc.queryForObject("SELECT recipient FROM mail_deliveries", String.class)).isEqualTo("confirm@example.test");
        assertThat(jdbc.queryForObject("SELECT category FROM mail_deliveries", String.class)).isEqualTo("PLATFORM");
        assertThat(owner.send("GET", "/api/v1/admin/mail/deliveries", null).body()).doesNotContain("confirm@example.test");
        assertThat(owner.send("POST", path + "/deletion-code", null).statusCode()).as("one a minute").isEqualTo(429);

        String emailed = emailedCode();
        assertThat(emailed).matches("[0-9]{6}");
        String wrong = emailed.equals("000000") ? "111111" : "000000";
        assertThat(delete(path, wrong).statusCode()).isEqualTo(400);
        jdbc.update("UPDATE platform_environments SET deletion_code_expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second'");
        assertThat(delete(path, emailed).statusCode()).as("after five minutes").isEqualTo(400);

        owner.send("POST", path + "/deletion-code", null);
        emailed = emailedCode();
        wrong = emailed.equals("000000") ? "111111" : "000000";
        for (int attempt = 0; attempt < 5; attempt++) delete(path, wrong);
        assertThat(delete(path, emailed).statusCode()).as("five attempts").isEqualTo(400);

        jdbc.update("UPDATE platform_environments SET deletion_code_expires_at = CURRENT_TIMESTAMP");
        owner.send("POST", path + "/deletion-code", null);
        assertThat(delete(path, emailedCode()).statusCode()).isEqualTo(202);
        assertThat(owner.send("POST", path + "/restore", null).statusCode()).as("already being deleted").isEqualTo(409);
        JsonNode delete = claim();
        assertThat(delete.path("kind").asString()).isEqualTo("DELETE");
        finish(delete, ",\"succeeded\":true");
        assertThat(JSON.readTree(owner.send("GET", "/api/v1/platform/environments", null).body()).path("environments").isEmpty()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'PLATFORM_ENVIRONMENT_DELETED'", Integer.class)).isPositive();
    }

    @Test void onlyASuperadminWithAFreshCodeSetsTheMailOfTheConsole() throws Exception {
        String path = "/api/v1/platform/mail/settings";
        company();
        jdbc.update("UPDATE user_two_factor SET last_step = 0");
        String settings = "{\"enabled\":true,\"host\":\"smtp.example.test\",\"port\":587,\"security\":\"STARTTLS\",\"username\":\"mailer\","
                + "\"password\":\"test-only-credential\",\"fromAddress\":\"no-reply@example.test\",\"fromName\":\"HDInbox\",\"version\":"
                + JSON.readTree(owner.send("GET", path, null).body()).path("version").asLong() + "}";
        assertThat(code(owner.send("PUT", path, settings))).as("no code").isEqualTo("TWO_FACTOR_REQUIRED");
        assertThat(code(owner.send("PUT", path, settings, "X-Two-Factor-Code", "000000"))).isEqualTo("TWO_FACTOR_CODE_INVALID");
        assertThat(JSON.readTree(owner.send("GET", path, null).body()).path("enabled").asBoolean()).isFalse();

        var saved = owner.send("PUT", path, settings, "X-Two-Factor-Code", Totp.code(decodedSecret, Totp.step(Instant.now())));
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        assertThat(saved.body()).contains("\"passwordConfigured\":true").doesNotContain("test-only-credential");
        assertThat(jdbc.queryForObject("SELECT enabled FROM mail_settings WHERE id = 1", Boolean.class)).as("the company's mail is separate").isFalse();
        assertThat(owner.send("GET", "/api/v1/admin/mail/settings", null).body()).doesNotContain("smtp.example.test");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'PLATFORM_MAIL_SETTINGS_UPDATED'", Integer.class)).isPositive();
    }

    @Test void afterThirtyDaysTwoFactorIsEnoughEvenWhenTheArchiveWasExtendedAndDataExpiresByItself() throws Exception {
        String path = company();
        archive(path, decodedSecret);
        finish(claim(), ",\"succeeded\":true");
        Instant before = Instant.parse(only().path("deleteAt").asString());
        assertThat(owner.send("POST", path + "/retention", "{\"months\":2}").statusCode()).isEqualTo(200);
        assertThat(Instant.parse(only().path("deleteAt").asString())).isAfter(before.plus(java.time.Duration.ofDays(58)));
        assertThat(owner.send("POST", path + "/retention", "{\"months\":13}").statusCode()).isEqualTo(400);

        Object platform = context.getBean("platformService");
        jdbc.update("UPDATE platform_environments SET archived_at = CURRENT_TIMESTAMP - INTERVAL '31 days'");
        assertThat(only().path("deletionNeedsEmailCode").asBoolean()).isFalse();
        ReflectionTestUtils.invokeMethod(platform, "requestDueDeletions");
        assertThat(agent("jobs/claim", "").statusCode()).as("the extended time has not passed").isEqualTo(204);
        assertThat(delete(path, "000000").statusCode()).isEqualTo(400);
        jdbc.update("UPDATE user_two_factor SET last_step = 0");
        assertThat(delete(path, Totp.code(decodedSecret, Totp.step(Instant.now()))).statusCode()).isEqualTo(202);
        finish(claim(), ",\"succeeded\":false,\"errorCode\":\"DELETE_FAILED\"");
        assertThat(only().path("job").path("errorCode").asString()).as("a failure keeps the company visible").isEqualTo("DELETE_FAILED");

        jdbc.update("UPDATE platform_environments SET delete_at = CURRENT_TIMESTAMP - INTERVAL '1 minute'");
        ReflectionTestUtils.invokeMethod(platform, "requestDueDeletions");
        assertThat(agent("jobs/claim", "").statusCode()).as("an hour between attempts").isEqualTo(204);
        jdbc.update("UPDATE platform_jobs SET created_at = created_at - INTERVAL '2 hours'");
        ReflectionTestUtils.invokeMethod(platform, "requestDueDeletions");
        ReflectionTestUtils.invokeMethod(platform, "requestDueDeletions");
        assertThat(claim().path("kind").asString()).isEqualTo("DELETE");
    }

    private byte[] decodedSecret;

    /** One running company; returns its console path. */
    private String company() throws Exception {
        agent("heartbeat", "{\"releases\":[\"v1\"],\"environments\":[]}");
        owner.login("owner@example.test", null);
        decodedSecret = enableTwoFactor(owner);
        String id = JSON.readTree(owner.send("POST", "/api/v1/platform/environments",
                "{\"name\":\"Firma\",\"slug\":\"firma\",\"adminEmail\":\"a@b.example\",\"adminName\":\"A\"}").body()).path("id").asString();
        finish(claim(), ",\"succeeded\":true");
        finish(claim(), ",\"succeeded\":true,\"activationToken\":\"one-time-value\",\"activationExpiresAt\":\"" + Instant.now().plusSeconds(3600) + "\"");
        jdbc.update("UPDATE user_two_factor SET last_step = 0");
        return "/api/v1/platform/environments/" + id;
    }

    private HttpResponse<String> archive(String path, byte[] secret) throws Exception {
        return owner.send("POST", path + "/archive", "{\"name\":\"Firma\",\"twoFactorCode\":\"" + Totp.code(secret, Totp.step(Instant.now())) + "\"}");
    }

    private HttpResponse<String> delete(String path, String code) throws Exception {
        return owner.send("POST", path + "/delete", "{\"code\":\"" + code + "\"}");
    }

    private JsonNode only() throws Exception {
        return JSON.readTree(owner.send("GET", "/api/v1/platform/environments", null).body()).path("environments").get(0);
    }

    private static String emailedCode() {
        byte[] stored = jdbc.queryForObject("SELECT deletion_code FROM platform_environments", byte[].class);
        return new String(context.getBean(com.unifiedsupportinbox.mail.MailSecretProtector.class).reveal("platform-deletion-code", stored),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String person(String role, String code) {
        return "{\"fullName\":\"Person\",\"email\":\"person@example.test\",\"role\":\"" + role + "\",\"active\":true,\"permissions\":[]"
                + (code == null ? "" : ",\"twoFactorCode\":\"" + code + "\"") + "}";
    }

    private byte[] enableTwoFactor(Browser browser) throws Exception {
        byte[] secret = decode(JSON.readTree(browser.send("POST", SETUP, null).body()).path("secret").asString());
        var confirmed = confirm(browser, PASSWORD, Totp.code(secret, Totp.step(Instant.now())));
        assertThat(confirmed.statusCode()).as(confirmed.body()).isEqualTo(204);
        return secret;
    }

    private static HttpResponse<String> confirm(Browser browser, String password, String code) throws Exception {
        return browser.send("POST", "/api/v1/users/me/two-factor/confirm", "{\"password\":\"" + password + "\",\"code\":\"" + code + "\"}");
    }

    private static String code(HttpResponse<String> response) {
        return JSON.readTree(response.body()).path("code").asString();
    }

    private static boolean setupRequired(HttpResponse<String> session) {
        assertThat(session.statusCode()).as(session.body()).isEqualTo(200);
        return JSON.readTree(session.body()).path("twoFactorSetupRequired").asBoolean();
    }

    private static byte[] decode(String base32) {
        var bits = new StringBuilder();
        for (char c : base32.toCharArray()) {
            bits.append("%5s".formatted(Integer.toBinaryString("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c))).replace(' ', '0'));
        }
        byte[] bytes = new byte[bits.length() / 8];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(bits.substring(i * 8, i * 8 + 8), 2);
        return bytes;
    }

    private static UUID user(String email, UserRole role) {
        UUID id = jdbc.queryForObject("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Person', ?, ?, TRUE) RETURNING id",
                UUID.class, email, context.getBean("bootstrapAdminPasswordEncoder", PasswordEncoder.class).encode(PASSWORD), role.name());
        if (role.administrator()) {
            for (String permission : PermissionCatalog.ALL) jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, ?)", id, permission);
        }
        return id;
    }

    private static String permissions(HttpResponse<String> session) {
        assertThat(session.statusCode()).as(session.body()).isEqualTo(200);
        return JSON.readTree(session.body()).path("effectivePermissions").toString();
    }

    private static HttpResponse<String> agent(String path, String body) throws Exception {
        return service("/api/v1/platform-agent/" + path, AGENT_TOKEN, body);
    }

    private static JsonNode claim() throws Exception {
        var response = agent("jobs/claim", "");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static void finish(JsonNode job, String result) throws Exception {
        var response = agent("jobs/" + job.path("jobId").asString() + "/finish", "{\"claimToken\":\"" + job.path("claimToken").asString() + "\"" + result + "}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(204);
    }

    private static HttpResponse<String> service(String path, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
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

        HttpResponse<String> upload(String path, byte[] file) throws Exception {
            send("GET", "/api/v1/auth/me", null);
            String csrf = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .map(HttpCookie::getValue).findFirst().orElse("");
            var body = new java.io.ByteArrayOutputStream();
            body.writeBytes("--test\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\nContent-Type: image/png\r\n\r\n"
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            body.writeBytes(file);
            body.writeBytes("\r\n--test--\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return http.send(HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "multipart/form-data; boundary=test")
                    .header("X-XSRF-TOKEN", csrf).PUT(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
