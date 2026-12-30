package com.unifiedsupportinbox.provider.slack.internal;

import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.SupportAccountOAuth;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Connects the shared Slack support account: a user token with only {@code chat:write} and {@code files:write} (user_scope), kept
 * separate from the bot token. Slack has no PKCE for this flow, so the verifier is ignored. The workspace
 * returned by Slack must equal the installed workspace; otherwise nothing is stored.
 */
@Component
class SlackSupportAccountOAuth implements SupportAccountOAuth {

    private static final String AUTHORIZE_URL = "https://slack.com/oauth/v2/authorize";
    private static final String SEND_SCOPE = "chat:write";
    private static final String FILES_SCOPE = "files:write";
    private static final String USER_SCOPE = SEND_SCOPE + "," + FILES_SCOPE;

    private final ConfiguredProviderSecretResolver secrets;
    private final InstalledProviderSecrets installed;
    private final ObjectMapper json;
    private final HttpClient http;
    private final String clientId;
    private final String defaultRef;
    private final String publicBaseUrl;
    private final URI accessEndpoint;
    private final SlackUserDirectory people;

    @Autowired
    SlackSupportAccountOAuth(ConfiguredProviderSecretResolver secrets, InstalledProviderSecrets installed,
            ObjectMapper json, UsiConfigurationProperties configuration,
            @Value("${usi.providers.slack.client-id:}") String clientId,
            @Value("${usi.providers.slack.default-secret-ref:slack/default}") String defaultRef,
            @Value("${usi.providers.slack.oauth-access-url:https://slack.com/api/oauth.v2.access}") String accessEndpoint,
            SlackUserDirectory people) {
        this.people = people;
        this.secrets = secrets;
        this.installed = installed;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        this.clientId = clientId == null ? "" : clientId.trim();
        this.defaultRef = defaultRef;
        this.publicBaseUrl = configuration.publicBaseUrl() == null ? "" : configuration.publicBaseUrl().toString();
        this.accessEndpoint = URI.create(accessEndpoint);
    }

    @Override
    public IntegrationProvider provider() {
        return IntegrationProvider.SLACK;
    }

    @Override
    public boolean ready(UUID integrationId) {
        if (clientId.isBlank() || publicBaseUrl.isBlank()) return false;
        var secret = secrets.resolve(defaultRef, SlackInstallationController.CLIENT_CREDENTIAL_FILE);
        secret.ifPresent(value -> Arrays.fill(value, (byte) 0));
        return secret.isPresent();
    }

    @Override
    public Optional<Account> connectedAccount(UUID integrationId) {
        byte[] credential = secrets.resolve(SupportAccountOAuth.secretRef(integrationId), CREDENTIAL_KEY_NAME)
                .orElse(null);
        if (credential == null) return Optional.empty();
        try {
            JsonNode account = json.readTree(credential);
            return Optional.of(new Account(account.path("workspace").asString(""), account.path("name").asString(null)));
        } finally {
            Arrays.fill(credential, (byte) 0);
        }
    }

    @Override
    public String authorizeUrl(UUID integrationId, String state, String codeChallenge, String expectedWorkspaceExternalId) {
        return AUTHORIZE_URL + "?client_id=" + encoded(clientId) + "&user_scope=" + encoded(USER_SCOPE)
                + "&redirect_uri=" + encoded(redirectUrl()) + "&state=" + encoded(state);
    }

    @Override
    public Outcome connect(UUID integrationId, String code, String codeVerifier, String expectedWorkspaceExternalId) {
        byte[] secret = secrets.resolve(defaultRef, SlackInstallationController.CLIENT_CREDENTIAL_FILE).orElse(null);
        if (secret == null) return Outcome.OAUTH_NOT_CONFIGURED;
        JsonNode response;
        try {
            response = exchange(code, secret);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        if (response == null || !response.path("ok").asBoolean(false)) return Outcome.EXCHANGE_FAILED;
        JsonNode user = response.path("authed_user");
        String token = user.path("access_token").asString("");
        String identity = user.path("id").asString("");
        List<String> scopes = scopes(user);
        if (!token.startsWith("xoxp-") || identity.isBlank() || !scopes.contains(SEND_SCOPE)) return Outcome.EXCHANGE_FAILED;
        String team = response.path("team").path("id").asString("");
        if (!expectedWorkspaceExternalId.equals(team)) return Outcome.WORKSPACE_MISMATCH;
        String name = people.name(integrationId, identity).orElse(identity);
        byte[] credential = json.writeValueAsBytes(Map.of(
                "accessToken", token, "name", name, "identity", identity, "workspace", team,
                "scope", scopes.contains(FILES_SCOPE) ? USER_SCOPE : SEND_SCOPE));
        try {
            installed.store(SupportAccountOAuth.secretRef(integrationId), CREDENTIAL_KEY_NAME, credential);
        } finally {
            Arrays.fill(credential, (byte) 0);
        }
        return Outcome.CONNECTED;
    }

    /** An account connected before file sending was added must be connected again. */
    static boolean mayUploadFiles(JsonNode account) {
        return scopes(account).contains(FILES_SCOPE);
    }

    private static List<String> scopes(JsonNode holder) {
        return List.of(holder.path("scope").asString("").split("[,\\s]+"));
    }

    private JsonNode exchange(String code, byte[] clientSecret) {
        String basic = Base64.getEncoder().encodeToString(
                (clientId + ":" + new String(clientSecret, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
        String body = "code=" + encoded(code) + "&redirect_uri=" + encoded(redirectUrl());
        try {
            HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(accessEndpoint)
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Basic " + basic)
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
            return response.statusCode() == 200 ? json.readTree(response.body()) : null;
        } catch (IOException | JacksonException exception) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private String redirectUrl() {
        return SupportAccountOAuth.callbackUrl(publicBaseUrl, IntegrationProvider.SLACK);
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
