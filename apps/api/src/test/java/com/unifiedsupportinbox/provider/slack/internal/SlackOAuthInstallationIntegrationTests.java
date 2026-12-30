package com.unifiedsupportinbox.provider.slack.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

/** DEC-ONBOARDING-WIZARD-001: manifest + OAuth install with a synthetic Slack token endpoint. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
class SlackOAuthInstallationIntegrationTests {

    static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    // Synthetic fixture with the bot-token prefix the controller requires; assembled so it is not mistaken for a real token.
    static final String TOKEN = "xoxb" + "-synthetic-installed-token";
    static final AtomicReference<String> RECEIVED_AUTHORIZATION = new AtomicReference<>();
    static final AtomicReference<String> RECEIVED_BODY = new AtomicReference<>();
    static HttpServer slack;
    static Path secrets;

    @Autowired SlackInstallationController controller;
    @Autowired ConfiguredProviderSecretResolver resolver;
    @Autowired JdbcTemplate jdbc;
    UsernamePasswordAuthenticationToken admin;

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) throws IOException {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        secrets = Files.createTempDirectory("usi-slack-oauth-secrets-");
        Path defaults = Files.createDirectories(secrets.resolve("slack/oauth-test"));
        Files.writeString(defaults.resolve("slack-client-secret"), "synthetic-client-secret");
        Files.writeString(defaults.resolve("slack-signing-secret"), "synthetic-signing-secret");
        slack = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slack.createContext("/api/oauth.v2.access", exchange -> {
            RECEIVED_AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));
            RECEIVED_BODY.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"ok\":true,\"token_type\":\"bot\",\"access_token\":\"" + TOKEN
                    + "\",\"team\":{\"id\":\"T0SYNTH1\",\"name\":\"Acme Support\"}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        slack.start();
        registry.add("usi.integration-secrets.backend", () -> "filesystem");
        registry.add("usi.integration-secrets.directory", () -> secrets.toAbsolutePath().toString());
        registry.add("usi.providers.slack.default-secret-ref", () -> "slack/oauth-test");
        registry.add("usi.providers.slack.client-id", () -> "1111.2222");
        registry.add("usi.public-base-url", () -> "https://usi.example.test");
        registry.add("usi.providers.slack.oauth-access-url",
                () -> "http://127.0.0.1:" + slack.getAddress().getPort() + "/api/oauth.v2.access");
    }

    @AfterAll
    static void stop() {
        slack.stop(0);
        POSTGRES.stop();
    }

    @BeforeEach
    void fixture() {
        TestInfrastructure.resetPostgres(POSTGRES);
        var user = jdbc.queryForObject("INSERT INTO users(email,display_name,role,active) VALUES ('oauth@example.test','OAuth Admin','ADMIN',TRUE) RETURNING id",
                java.util.UUID.class);
        admin = new UsernamePasswordAuthenticationToken(user.toString(), "",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("manage_integrations")));
    }

    @Test
    void manifestCarriesInstanceUrlsAndReviewedScopesButNoCredential() throws Exception {
        var view = controller.manifest(admin).getBody();
        var manifest = new ObjectMapper().readTree(view.manifest());
        assertThat(manifest.at("/oauth_config/redirect_urls/0").asString())
                .isEqualTo("https://usi.example.test/api/v1/admin/integrations/slack/oauth/callback");
        assertThat(manifest.at("/settings/event_subscriptions/request_url").asString())
                .isEqualTo("https://test.example.invalid/api/v1/providers/slack/events");
        assertThat(manifest.at("/oauth_config/scopes/bot").toString()).doesNotContain("chat:write.public", "im:", "mpim:");
        assertThat(view.createAppUrl()).startsWith("https://api.slack.com/apps?new_app=1&manifest_json=");
        assertThat(view.oauthReady()).isTrue();
        assertThat(view.toString()).doesNotContain("synthetic-client-secret", "synthetic-signing-secret");
    }

    @Test
    void oauthInstallStoresTheBotTokenEncryptedAndCreatesTheWorkspaceIntegration() {
        MockHttpSession session = new MockHttpSession();
        URI authorize = URI.create(controller.start(admin, session).getBody().authorizeUrl());
        assertThat(authorize.getHost()).isEqualTo("slack.com");
        String state = query(authorize, "state");
        assertThat(query(authorize, "client_id")).isEqualTo("1111.2222");

        var response = controller.callback(admin, session, "synthetic-code", state, null);

        assertThat(response.getHeaders().getLocation()).asString().startsWith("https://usi.example.test/settings?tab=integrations&slack=connected" + "&integration=");
        assertThat(RECEIVED_AUTHORIZATION.get()).isEqualTo("Basic " + java.util.Base64.getEncoder()
                .encodeToString("1111.2222:synthetic-client-secret".getBytes(StandardCharsets.UTF_8)));
        assertThat(RECEIVED_BODY.get()).contains("code=synthetic-code");
        var row = jdbc.queryForMap("SELECT workspace_external_id, secret_ref, display_name FROM integrations WHERE provider='SLACK'");
        assertThat(row).containsEntry("workspace_external_id", "T0SYNTH1").containsEntry("secret_ref", "installed/slack/T0SYNTH1")
                .containsEntry("display_name", "Acme Support");
        byte[] ciphertext = jdbc.queryForObject("SELECT ciphertext FROM provider_installed_secrets WHERE secret_ref='installed/slack/T0SYNTH1'", byte[].class);
        assertThat(new String(ciphertext, StandardCharsets.ISO_8859_1)).doesNotContain(TOKEN);
        assertThat(new String(resolver.resolve("installed/slack/T0SYNTH1", "slack-bot-token").orElseThrow(), StandardCharsets.UTF_8)).isEqualTo(TOKEN);
        // The signing secret is app-level and still comes from the default secret reference.
        assertThat(new String(resolver.resolve("installed/slack/T0SYNTH1", "slack-signing-secret").orElseThrow(), StandardCharsets.UTF_8))
                .isEqualTo("synthetic-signing-secret");

        // The state is single-use: replaying the callback cannot install again.
        var replay = controller.callback(admin, session, "synthetic-code", state, null);
        assertThat(replay.getHeaders().getLocation().toString()).endsWith("slack=error&reason=STATE_MISMATCH");
    }

    @Test
    void foreignStateDeniedAccessAndNonAdministratorsAreRejected() {
        MockHttpSession session = new MockHttpSession();
        controller.start(admin, session);
        assertThat(controller.callback(admin, session, "code", "forged", null).getHeaders().getLocation().toString())
                .endsWith("reason=STATE_MISMATCH");
        String state = query(URI.create(controller.start(admin, session).getBody().authorizeUrl()), "state");
        assertThat(controller.callback(admin, session, null, state, "access_denied").getHeaders().getLocation().toString())
                .endsWith("reason=ACCESS_DENIED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM integrations", Integer.class)).isZero();
        var user = new UsernamePasswordAuthenticationToken("user", "", List.of(new SimpleGrantedAuthority("ROLE_USER")));
        assertThatThrownBy(() -> controller.manifest(user)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> controller.start(user, new MockHttpSession())).isInstanceOf(ApiProblemException.class);
    }

    private static String query(URI uri, String name) {
        for (String part : uri.getRawQuery().split("&")) {
            String[] pair = part.split("=", 2);
            if (pair[0].equals(name)) return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
        }
        throw new AssertionError("missing " + name);
    }
}
