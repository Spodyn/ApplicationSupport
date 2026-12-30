package com.unifiedsupportinbox.provider.slack.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import com.unifiedsupportinbox.integration.ProviderIntegrationProvisioning;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Short Slack connection path (DEC-ONBOARDING-WIZARD-001): a generated app manifest with this instance's
 * callback URLs, then "Add to Slack" OAuth. The bot token returned by Slack is stored encrypted under
 * {@code installed/slack/<team_id>}; the browser never sees it. The client secret and signing secret stay in
 * the server secret directory under the default Slack reference.
 */
@RestController
@RequestMapping("/api/v1/admin/integrations/slack")
class SlackInstallationController {

    static final String CLIENT_CREDENTIAL_FILE = "slack-client-secret";
    static final String STATE_ATTRIBUTE = "usi.slack.oauth.state";
    private static final String AUTHORIZE_URL = "https://slack.com/oauth/v2/authorize";
    private static final String SCOPES = "channels:read,channels:history,groups:read,groups:history,chat:write,files:write,files:read,users:read";
    private static final Pattern TEAM_ID = Pattern.compile("[TE][A-Z0-9]{2,31}");
    private static final Duration STATE_LIFETIME = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ConfiguredProviderSecretResolver secrets;
    private final InstalledProviderSecrets installed;
    private final ProviderIntegrationProvisioning provisioning;
    private final ProviderIntegrationCredentialLookup integrations;
    private final ObjectMapper json;
    private final HttpClient http;
    private final String clientId;
    private final String defaultRef;
    private final String eventsUrl;
    private final String publicBaseUrl;
    private final URI accessEndpoint;

    @Autowired
    SlackInstallationController(ConfiguredProviderSecretResolver secrets, InstalledProviderSecrets installed,
            ProviderIntegrationProvisioning provisioning, ProviderIntegrationCredentialLookup integrations, ObjectMapper json,
            UsiConfigurationProperties configuration,
            @Value("${usi.providers.slack.client-id:}") String clientId,
            @Value("${usi.providers.slack.default-secret-ref:slack/default}") String defaultRef,
            @Value("${usi.provider-callbacks.slack:}") String eventsUrl,
            @Value("${usi.providers.slack.oauth-access-url:https://slack.com/api/oauth.v2.access}") String accessEndpoint) {
        this.secrets = secrets;
        this.installed = installed;
        this.provisioning = provisioning;
        this.integrations = integrations;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        this.clientId = clientId == null ? "" : clientId.trim();
        this.defaultRef = defaultRef;
        this.eventsUrl = eventsUrl == null ? "" : eventsUrl.trim();
        String base = configuration.publicBaseUrl() == null ? "" : configuration.publicBaseUrl().toString();
        this.publicBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.accessEndpoint = URI.create(accessEndpoint);
    }

    record ManifestView(String manifest, String createAppUrl, String redirectUrl, String eventsUrl, boolean oauthReady) { }

    record AuthorizeView(String authorizeUrl) { }

    /** The manifest contains only public URLs and scopes, never a credential. */
    @GetMapping("/manifest")
    ResponseEntity<ManifestView> manifest(Authentication actor) {
        authorize(actor);
        String manifest;
        try (var source = getClass().getResourceAsStream("/slack/manifest.template.json")) {
            if (source == null) throw new IllegalStateException("Slack manifest template is unavailable.");
            manifest = new String(source.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("__OAUTH_REDIRECT__", redirectUrl())
                    .replace("__EVENTS_URL__", eventsUrl);
        } catch (IOException exception) {
            throw new IllegalStateException("Slack manifest template is unavailable.", exception);
        }
        String compact = json.readTree(manifest).toString();
        String createUrl = "https://api.slack.com/apps?new_app=1&manifest_json=" + URLEncoder.encode(compact, StandardCharsets.UTF_8);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ManifestView(manifest, createUrl, redirectUrl(), eventsUrl, oauthReady()));
    }

    @GetMapping("/oauth/start")
    ResponseEntity<AuthorizeView> start(Authentication actor, HttpSession session) {
        authorize(actor);
        if (!oauthReady()) {
            throw ApiProblemException.validationFailed(
                    "Slack OAuth needs USI_SLACK_CLIENT_ID and the slack-client-secret file in the default Slack secret reference.");
        }
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        session.setAttribute(STATE_ATTRIBUTE, state + "|" + Instant.now().plus(STATE_LIFETIME).toEpochMilli());
        String url = AUTHORIZE_URL + "?client_id=" + encoded(clientId) + "&scope=" + encoded(SCOPES)
                + "&redirect_uri=" + encoded(redirectUrl()) + "&state=" + encoded(state);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new AuthorizeView(url));
    }

    /**
     * Slack sends the administrator's browser back here. The state is single-use and bound to the session that
     * started the flow, which defeats login CSRF and replay. The provider call runs outside any transaction.
     */
    @GetMapping("/oauth/callback")
    ResponseEntity<Void> callback(Authentication actor, HttpSession session,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error) {
        authorize(actor);
        Object expected = session.getAttribute(STATE_ATTRIBUTE);
        session.removeAttribute(STATE_ATTRIBUTE);
        if (!validState(expected, state)) return back("error", "STATE_MISMATCH");
        if (error != null && !error.isBlank()) return back("error", "access_denied".equals(error) ? "ACCESS_DENIED" : "PROVIDER_ERROR");
        if (code == null || code.isBlank() || code.length() > 512) return back("error", "MISSING_CODE");
        byte[] secret = secrets.resolve(defaultRef, CLIENT_CREDENTIAL_FILE).orElse(null);
        if (secret == null) return back("error", "OAUTH_NOT_CONFIGURED");
        Exchange exchange;
        try {
            exchange = exchange(code, secret);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        if (exchange == null) return back("error", "EXCHANGE_FAILED");
        try {
            String ref = InstalledProviderSecrets.PREFIX + "slack/" + exchange.teamId();
            installed.store(ref, SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE, exchange.token());
            var existing = integrations.findForProvider(IntegrationProvider.SLACK).stream()
                    .filter(row -> exchange.teamId().equals(row.workspaceExternalId())).findFirst();
            String name = exchange.teamName() == null || exchange.teamName().isBlank() ? exchange.teamId() : exchange.teamName();
            if (existing.isPresent()) {
                provisioning.updateIntegration(actor, existing.get().integrationId(), IntegrationProvider.SLACK, name,
                        exchange.teamId(), name, ref);
            } else {
                provisioning.createIntegration(actor, IntegrationProvider.SLACK, name, exchange.teamId(), name, ref);
            }
            String connection = integrations.findForProvider(IntegrationProvider.SLACK).stream()
                    .filter(row -> exchange.teamId().equals(row.workspaceExternalId())).findFirst()
                    .map(row -> "&integration=" + row.integrationId()).orElse("");
            return back("connected" + connection, null);
        } catch (ApiProblemException problem) {
            return back("error", "INTEGRATION_REJECTED");
        } finally {
            Arrays.fill(exchange.token(), (byte) 0);
        }
    }

    private record Exchange(String teamId, String teamName, byte[] token) { }

    private Exchange exchange(String code, byte[] clientSecret) {
        String secret = new String(clientSecret, StandardCharsets.UTF_8);
        String body = "code=" + encoded(code) + "&redirect_uri=" + encoded(redirectUrl());
        String basic = Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
        try {
            HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(accessEndpoint)
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Basic " + basic)
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) return null;
            JsonNode root = json.readTree(response.body());
            if (!root.path("ok").asBoolean(false) || !"bot".equals(root.path("token_type").asString(""))) return null;
            String token = root.path("access_token").asString("");
            String teamId = root.path("team").path("id").asString("");
            if (!token.startsWith("xoxb-") || !TEAM_ID.matcher(teamId).matches()) return null;
            return new Exchange(teamId, root.path("team").path("name").asString(""), token.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | JacksonException exception) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static boolean validState(Object expected, String actual) {
        if (!(expected instanceof String stored) || actual == null) return false;
        int separator = stored.lastIndexOf('|');
        if (separator <= 0) return false;
        long expires;
        try {
            expires = Long.parseLong(stored.substring(separator + 1));
        } catch (NumberFormatException invalid) {
            return false;
        }
        if (Instant.now().toEpochMilli() > expires) return false;
        return MessageDigest.isEqual(stored.substring(0, separator).getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    private boolean oauthReady() {
        if (clientId.isBlank() || publicBaseUrl.isBlank()) return false;
        var secret = secrets.resolve(defaultRef, CLIENT_CREDENTIAL_FILE);
        secret.ifPresent(value -> Arrays.fill(value, (byte) 0));
        return secret.isPresent();
    }

    private String redirectUrl() {
        return publicBaseUrl + "/api/v1/admin/integrations/slack/oauth/callback";
    }

    private ResponseEntity<Void> back(String outcome, String reason) {
        String target = publicBaseUrl + "/settings?tab=integrations&slack=" + outcome + (reason == null ? "" : "&reason=" + reason);
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, target)
                .cacheControl(CacheControl.noStore()).build();
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static void authorize(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))
                || actor.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("manage_integrations"))) {
            throw ApiProblemException.accessDenied();
        }
    }
}
