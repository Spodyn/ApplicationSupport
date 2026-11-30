package com.unifiedsupportinbox.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.identity.UserRole;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("integration")
class AppearancePreferencesIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PATH = "/api/v1/users/me/appearance-preferences";
    private static ConfigurableApplicationContext context;
    private static UserAccountRepository users;
    private static JdbcTemplate jdbc;
    private static PasswordEncoder encoder;
    private static URI baseUri;

    @BeforeAll
    static void startApplication() {
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true",
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never",
                "--usi.bootstrap-admin.enabled=false");
        users = context.getBean(UserAccountRepository.class);
        jdbc = context.getBean(JdbcTemplate.class);
        encoder = context.getBean("bootstrapAdminPasswordEncoder", PasswordEncoder.class);
        Integer port = context.getEnvironment().getProperty("local.server.port", Integer.class);
        baseUri = URI.create("http://127.0.0.1:" + port);
    }

    @AfterAll
    static void stopApplication() {
        if (context != null) context.close();
        POSTGRES.stop();
    }

    @BeforeEach
    void resetState() {
        jdbc.update("DELETE FROM spring_session_attributes");
        jdbc.update("DELETE FROM spring_session");
        jdbc.update("DELETE FROM user_permissions");
        jdbc.update("DELETE FROM cases");
        jdbc.update("DELETE FROM channels");
        jdbc.update("DELETE FROM integrations");
        jdbc.update("DELETE FROM customers");
        jdbc.update("DELETE FROM users");
    }

    @Test
    void ordinaryAccountsStoreTheirOwnAppearanceAcrossSessionsWithoutAdministrativeAccess() throws Exception {
        UUID first = createUser("first@example.com");
        UUID second = createUser("second@example.com");
        CookieManager firstCookies = login("first@example.com");
        CookieManager secondCookies = login("second@example.com");

        assertThat(read(firstCookies)).isEqualTo(JSON.readTree("{\"look\":\"VIOLET\",\"mode\":\"DARK\",\"saved\":false}"));
        // A target account in the body is ignored: identity comes from the session.
        var saved = save(firstCookies, "{\"look\":\"PRECISION\",\"mode\":\"LIGHT\",\"userId\":\"" + second + "\"}", true);
        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(saved.body()).path("saved").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT user_id FROM user_appearance_preferences", UUID.class)).isEqualTo(first);

        // A new session, as after sign-out or on another device, sees the stored choice.
        assertThat(read(login("first@example.com")))
                .isEqualTo(JSON.readTree("{\"look\":\"PRECISION\",\"mode\":\"LIGHT\",\"saved\":true}"));
        assertThat(read(secondCookies)).isEqualTo(JSON.readTree("{\"look\":\"VIOLET\",\"mode\":\"DARK\",\"saved\":false}"));
        assertThat(get(client(firstCookies), "/api/v1/admin/settings").statusCode()).isEqualTo(403);

        // Theme and light/dark change independently.
        assertThat(save(firstCookies, "{\"look\":\"PRECISION\",\"mode\":\"DARK\"}", true).statusCode()).isEqualTo(200);
        assertThat(read(firstCookies).path("look").asString()).isEqualTo("PRECISION");
        assertThat(read(firstCookies).path("mode").asString()).isEqualTo("DARK");
    }

    @Test
    void rejectsUnauthenticatedForgedAndInvalidWritesWithoutMutation() throws Exception {
        assertThat(get(client(new CookieManager()), PATH).statusCode()).isEqualTo(401);
        createUser("user@example.com");
        CookieManager cookies = login("user@example.com");
        assertThat(save(cookies, "{\"look\":\"PRECISION\",\"mode\":\"LIGHT\"}", false).statusCode()).isEqualTo(403);
        for (String body : new String[] {"{}", "{\"look\":\"VIOLET\"}", "{\"mode\":\"DARK\"}",
                "{\"look\":\"NEON\",\"mode\":\"DARK\"}", "{\"look\":\"VIOLET\",\"mode\":\"SYSTEM\"}"}) {
            assertThat(save(cookies, body, true).statusCode()).as(body).isEqualTo(400);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_appearance_preferences", Integer.class)).isZero();
    }

    @Test
    void writesOnlyChangedAppearanceToThePersonalOutbox() throws Exception {
        UUID user = createUser("owner@example.com");
        CookieManager cookies = login("owner@example.com");
        assertThat(save(cookies, "{\"look\":\"PRECISION\",\"mode\":\"DARK\"}", true).statusCode()).isEqualTo(200);
        assertThat(save(cookies, "{\"look\":\"PRECISION\",\"mode\":\"DARK\"}", true).statusCode()).isEqualTo(200);
        assertThat(hints(user)).isEqualTo(1);
        assertThat(save(cookies, "{\"look\":\"PRECISION\",\"mode\":\"LIGHT\"}", true).statusCode()).isEqualTo(200);
        assertThat(hints(user)).isEqualTo(2);
    }

    private int hints(UUID user) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'application.preferences_changed' AND payload_json->>'userId' = ?", Integer.class, user.toString());
    }

    private static JsonNode read(CookieManager cookies) throws Exception {
        var response = get(client(cookies), PATH);
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static HttpResponse<String> save(CookieManager cookies, String body, boolean withCsrf) throws Exception {
        var request = HttpRequest.newBuilder(baseUri.resolve(PATH)).header("Content-Type", "application/json");
        if (withCsrf) request.header("X-XSRF-TOKEN", cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN")).findFirst().orElseThrow().getValue());
        return client(cookies).send(request.PUT(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static UUID createUser(String email) {
        return users.saveAndFlush(new UserAccount(
                email, email, encoder.encode(testCredential()), UserRole.USER, true, null, null)).id();
    }

    private static CookieManager login(String email) throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = client(cookies);
        get(http, "/api/v1/auth/me");
        String csrf = cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow().getValue();
        HttpRequest request = HttpRequest.newBuilder(baseUri.resolve("/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", csrf)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"email\":\"" + email + "\",\"password\":\"" + testCredential() + "\"}"))
                .build();
        assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        return cookies;
    }

    private static HttpClient client(CookieManager cookies) {
        return HttpClient.newBuilder().cookieHandler(cookies).build();
    }

    private static HttpResponse<String> get(HttpClient http, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(baseUri.resolve(path))
                .header("Accept", "application/json").GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String testCredential() {
        return "test-only-appearance-credential";
    }
}
