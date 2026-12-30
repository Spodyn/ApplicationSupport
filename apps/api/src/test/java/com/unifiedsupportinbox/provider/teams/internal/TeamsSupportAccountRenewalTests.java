package com.unifiedsupportinbox.provider.teams.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

class TeamsSupportAccountRenewalTests {
    private final ObjectMapper json = new ObjectMapper();

    /** Microsoft refuses a renewal that asks for a permission nobody granted, which would stop sending. */
    @ParameterizedTest
    @ValueSource(strings = {"ChannelMessage.Send", "ChannelMessage.Send ChannelMessage.ReadWrite",
            "ChannelMessage.Send ChannelMessage.ReadWrite Files.ReadWrite.All"})
    void renewalAsksOnlyForWhatWasGrantedAndKeepsIt(String granted) throws Exception {
        var request = new AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            request.set(URLDecoder.decode(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), StandardCharsets.UTF_8));
            byte[] body = "{\"access_token\":\"renewed\",\"expires_in\":3600}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var secrets = mock(ConfiguredProviderSecretResolver.class);
            when(secrets.resolve(anyString(), anyString())).thenAnswer(ignored -> Optional.of("synthetic".getBytes(StandardCharsets.UTF_8)));
            var accounts = new TeamsSupportAccountOAuth(secrets, mock(InstalledProviderSecrets.class), json,
                    mock(UsiConfigurationProperties.class), new TeamsApplications("client", "tenant"),
                    mock(com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup.class), "teams/default",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/", "");

            var renewed = accounts.renew(java.util.UUID.randomUUID(), json.readTree("{\"workspace\":\"tenant\",\"refreshToken\":\"old\",\"identity\":\"me\",\"scope\":\""
                    + granted + "\"}")).orElseThrow();

            assertThat(renewed.path("scope").asString()).isEqualTo(granted);
            assertThat(TeamsSupportAccountOAuth.mayDelete(renewed)).isEqualTo(granted.contains("ReadWrite"));
            assertThat(request.get().contains("ChannelMessage.ReadWrite")).isEqualTo(granted.contains("ReadWrite"));
            assertThat(request.get()).contains("https://graph.microsoft.com/ChannelMessage.Send");

            // The files of a channel are read only with an account that was allowed to.
            when(secrets.resolve(anyString(), org.mockito.ArgumentMatchers.eq("support-account"))).thenAnswer(ignored -> Optional.of(
                    ("{\"workspace\":\"tenant\",\"refreshToken\":\"old\",\"scope\":\"" + granted + "\"}").getBytes(StandardCharsets.UTF_8)));
            assertThat(accounts.filesToken(java.util.UUID.randomUUID()))
                    .isEqualTo(granted.contains("Files") ? Optional.of("renewed") : Optional.empty());
        } finally {
            server.stop(0);
        }
    }
}
