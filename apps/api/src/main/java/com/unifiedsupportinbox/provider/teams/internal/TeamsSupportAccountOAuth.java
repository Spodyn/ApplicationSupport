package com.unifiedsupportinbox.provider.teams.internal;

import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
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
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Connects the shared Teams support account: Microsoft Graph delegated {@code ChannelMessage.Send} and
 * {@code ChannelMessage.ReadWrite} (used only to delete the account's own replies) and {@code Files.ReadWrite.All}
 * (used only to put attachments of a reply into the files of its channel) through the
 * authorization-code flow with PKCE (S256). The tenant and the user object id come from the id_token, which is
 * accepted only after its RS256 signature, issuer, audience (our client id), validity time, {@code tid} and
 * {@code oid} are verified; the tenant must equal the installed tenant, otherwise nothing is stored.
 */
@Component
class TeamsSupportAccountOAuth implements SupportAccountOAuth {

    private static final Logger LOG = LoggerFactory.getLogger(TeamsSupportAccountOAuth.class);
    private static final String SEND_SCOPE = "ChannelMessage.Send";
    private static final String DELETE_SCOPE = "ChannelMessage.ReadWrite";
    private static final String GRAPH = "https://graph.microsoft.com/";
    private static final String FILES_SCOPE = "Files.ReadWrite.All";
    private static final java.util.List<String> SCOPES = java.util.List.of(SEND_SCOPE, DELETE_SCOPE, FILES_SCOPE);
    private static final String REQUESTED_SCOPE = requestedScope(String.join(" ", SCOPES));
    private static final String CLIENT_CREDENTIAL_FILE = "teams-client-secret";
    private static final String AUTHORITY = "https://login.microsoftonline.com/";

    private final ConfiguredProviderSecretResolver secrets;
    private final InstalledProviderSecrets installed;
    private final ObjectMapper json;
    private final HttpClient http;
    private final TeamsApplications applications;
    private final ProviderIntegrationCredentialLookup integrations;
    private final String defaultRef;
    private final String publicBaseUrl;
    private final String tokenUrlOverride;
    private final String jwksUrlOverride;

    @Autowired
    TeamsSupportAccountOAuth(ConfiguredProviderSecretResolver secrets, InstalledProviderSecrets installed,
            ObjectMapper json, UsiConfigurationProperties configuration,
            TeamsApplications applications, ProviderIntegrationCredentialLookup integrations,
            @Value("${usi.providers.teams.default-secret-ref:teams/default}") String defaultRef,
            @Value("${usi.providers.teams.oauth-token-url:}") String tokenUrlOverride,
            @Value("${usi.providers.teams.oauth-jwks-url:}") String jwksUrlOverride) {
        this.secrets = secrets;
        this.installed = installed;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        this.applications = applications;
        this.integrations = integrations;
        this.defaultRef = defaultRef;
        this.publicBaseUrl = configuration.publicBaseUrl() == null ? "" : configuration.publicBaseUrl().toString();
        this.tokenUrlOverride = tokenUrlOverride == null ? "" : tokenUrlOverride.trim();
        this.jwksUrlOverride = jwksUrlOverride == null ? "" : jwksUrlOverride.trim();
    }

    @Override
    public IntegrationProvider provider() {
        return IntegrationProvider.TEAMS;
    }

    @Override
    public boolean ready(UUID integrationId) {
        if (applications.of(integrationId).clientId().isBlank() || publicBaseUrl.isBlank()) return false;
        var secret = secrets.resolve(applicationSecretRef(integrationId), CLIENT_CREDENTIAL_FILE);
        secret.ifPresent(value -> Arrays.fill(value, (byte) 0));
        return secret.isPresent();
    }

    @Override
    public java.util.Optional<Account> connectedAccount(UUID integrationId) {
        byte[] credential = secrets.resolve(SupportAccountOAuth.secretRef(integrationId), CREDENTIAL_KEY_NAME)
                .orElse(null);
        if (credential == null) return java.util.Optional.empty();
        try {
            JsonNode account = json.readTree(credential);
            return java.util.Optional.of(new Account(account.path("workspace").asString(""), account.path("name").asString(null)));
        } finally {
            Arrays.fill(credential, (byte) 0);
        }
    }

    @Override
    public String authorizeUrl(UUID integrationId, String state, String codeChallenge, String expectedWorkspaceExternalId) {
        return AUTHORITY + encoded(expectedWorkspaceExternalId) + "/oauth2/v2.0/authorize?client_id=" + encoded(applications.of(integrationId).clientId())
                + "&response_type=code&response_mode=query&scope=" + encoded(REQUESTED_SCOPE)
                + "&redirect_uri=" + encoded(redirectUrl()) + "&state=" + encoded(state)
                + "&code_challenge=" + encoded(codeChallenge) + "&code_challenge_method=S256";
    }

    @Override
    public Outcome connect(UUID integrationId, String code, String codeVerifier, String expectedWorkspaceExternalId) {
        byte[] secret = secrets.resolve(applicationSecretRef(integrationId), CLIENT_CREDENTIAL_FILE).orElse(null);
        if (secret == null) return Outcome.OAUTH_NOT_CONFIGURED;
        String clientId = applications.of(integrationId).clientId();
        JsonNode response;
        try {
            response = exchange(clientId, code, codeVerifier, secret, expectedWorkspaceExternalId);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        if (response == null) return Outcome.EXCHANGE_FAILED;
        Map<String, Object> claims = verifiedIdTokenClaims(response.path("id_token").asString(""),
                expectedWorkspaceExternalId, clientId);
        String tenant = String.valueOf(claims.getOrDefault("tid", ""));
        String identity = String.valueOf(claims.getOrDefault("oid", ""));
        String access = response.path("access_token").asString("");
        String refresh = response.path("refresh_token").asString("");
        String scopes = response.path("scope").asString("");
        if (tenant.isBlank() || identity.isBlank() || access.isBlank() || refresh.isBlank()
                || !granted(scopes, SEND_SCOPE)) {
            LOG.warn("Teams support account response incomplete: tenant={}, identity={}, access={}, refresh={}, scope={}",
                    !tenant.isBlank(), !identity.isBlank(), !access.isBlank(), !refresh.isBlank(), !scopes.isBlank());
            return Outcome.EXCHANGE_FAILED;
        }
        if (!expectedWorkspaceExternalId.equals(tenant)) return Outcome.TENANT_MISMATCH;
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put("accessToken", access);
        credential.put("refreshToken", refresh);
        credential.put("expiresAt", Instant.now().plusSeconds(response.path("expires_in").asLong(3600)).getEpochSecond());
        credential.put("identity", identity);
        credential.put("workspace", tenant);
        Object name = claims.getOrDefault("preferred_username", claims.get("name"));
        if (name != null) credential.put("name", String.valueOf(name));
        credential.put("scope", granted(scopes));
        byte[] plaintext = json.writeValueAsBytes(credential);
        try {
            installed.store(SupportAccountOAuth.secretRef(integrationId), CREDENTIAL_KEY_NAME, plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
        return Outcome.CONNECTED;
    }

    /**
     * Renews an expired account credential with its refresh token and stores the result. Empty when Microsoft
     * refuses or cannot be reached; the stored credential then stays as it was.
     */
    java.util.Optional<JsonNode> renew(UUID integrationId, JsonNode account) {
        String tenant = account.path("workspace").asString("");
        String refresh = account.path("refreshToken").asString("");
        // Asking for more than was granted would make Microsoft refuse the renewal and stop sending.
        String scope = granted(account.path("scope").asString(""));
        if (tenant.isBlank() || refresh.isBlank()) return java.util.Optional.empty();
        byte[] secret = secrets.resolve(applicationSecretRef(integrationId), CLIENT_CREDENTIAL_FILE).orElse(null);
        if (secret == null) return java.util.Optional.empty();
        JsonNode response;
        try {
            response = token("grant_type=refresh_token&client_id=" + encoded(applications.of(integrationId).clientId())
                    + "&client_secret=" + encoded(new String(secret, StandardCharsets.UTF_8).strip())
                    + "&refresh_token=" + encoded(refresh) + "&scope=" + encoded(requestedScope(scope)), tenant);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        if (response == null || response.path("access_token").asString("").isBlank()) return java.util.Optional.empty();
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put("accessToken", response.path("access_token").asString(""));
        credential.put("refreshToken", response.path("refresh_token").asString(refresh));
        credential.put("expiresAt", Instant.now().plusSeconds(response.path("expires_in").asLong(3600)).getEpochSecond());
        credential.put("identity", account.path("identity").asString(""));
        credential.put("workspace", tenant);
        if (account.hasNonNull("name")) credential.put("name", account.path("name").asString(""));
        credential.put("scope", scope);
        byte[] plaintext = json.writeValueAsBytes(credential);
        try {
            installed.store(SupportAccountOAuth.secretRef(integrationId), CREDENTIAL_KEY_NAME, plaintext);
            return java.util.Optional.of(json.readTree(plaintext));
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    /** A valid access token of an account that was allowed to work with files; empty otherwise. */
    java.util.Optional<String> filesToken(UUID integrationId) {
        byte[] credential = secrets.resolve(SupportAccountOAuth.secretRef(integrationId), CREDENTIAL_KEY_NAME).orElse(null);
        if (credential == null) return java.util.Optional.empty();
        JsonNode account;
        try {
            account = json.readTree(credential);
        } finally {
            Arrays.fill(credential, (byte) 0);
        }
        if (!mayShareFiles(account)) return java.util.Optional.empty();
        return (account.path("expiresAt").asLong(0) > Instant.now().getEpochSecond()
                ? java.util.Optional.of(account) : renew(integrationId, account))
                .map(current -> current.path("accessToken").asString(""));
    }

    /** An account connected before deletion was added must be connected again. */
    static boolean mayDelete(JsonNode account) {
        return granted(account.path("scope").asString(""), DELETE_SCOPE);
    }

    /** Without this permission the account sends text and images only. */
    static boolean mayShareFiles(JsonNode account) {
        return granted(account.path("scope").asString(""), FILES_SCOPE);
    }

    /** The permissions USI uses out of everything Microsoft reports. */
    private static String granted(String scopes) {
        return SCOPES.stream().filter(permission -> granted(scopes, permission)).collect(java.util.stream.Collectors.joining(" "));
    }

    private static boolean granted(String scopes, String permission) {
        return java.util.Arrays.stream(scopes.split("\\s+"))
                .anyMatch(scope -> scope.regionMatches(true, Math.max(0, scope.length() - permission.length()), permission, 0,
                        permission.length()) && (scope.length() == permission.length()
                        || scope.charAt(scope.length() - permission.length() - 1) == '/'));
    }

    private static String requestedScope(String permissions) {
        return GRAPH + permissions.replace(" ", " " + GRAPH) + " offline_access openid profile";
    }

    private JsonNode exchange(String clientId, String code, String verifier, byte[] clientSecret, String tenant) {
        String body = "grant_type=authorization_code&client_id=" + encoded(clientId)
                + "&client_secret=" + encoded(new String(clientSecret, StandardCharsets.UTF_8).strip())
                + "&code=" + encoded(code) + "&redirect_uri=" + encoded(redirectUrl())
                + "&code_verifier=" + encoded(verifier) + "&scope=" + encoded(REQUESTED_SCOPE);
        return token(body, tenant);
    }

    private JsonNode token(String body, String tenant) {
        URI endpoint = URI.create(tokenUrlOverride.isEmpty()
                ? AUTHORITY + encoded(tenant) + "/oauth2/v2.0/token" : tokenUrlOverride);
        try {
            HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 200) return json.readTree(response.body());
            LOG.warn("Teams support account token request refused: status={}, microsoftErrorCode={}",
                    response.statusCode(), microsoftErrorCode(response.body()));
            return null;
        } catch (IOException | JacksonException exception) {
            LOG.warn("Teams support account token request failed: {}", exception.getClass().getSimpleName());
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Only the numeric AADSTS code; the description can name the account and is never logged. */
    private int microsoftErrorCode(byte[] body) {
        try {
            return json.readTree(body).path("error_codes").path(0).asInt(0);
        } catch (JacksonException notJson) {
            return 0;
        }
    }

    /**
     * Verified id_token claims, or an empty map when the token is not trustworthy (nothing is logged or stored then).
     * The signature is checked against the JWKS of the trusted Microsoft configuration for the expected tenant only;
     * no key location is ever taken from the token.
     */
    private Map<String, Object> verifiedIdTokenClaims(String idToken, String expectedTenant, String clientId) {
        if (idToken.isBlank()) return Map.of();
        try {
            Jwt jwt = idTokenDecoder(expectedTenant, clientId).decode(idToken);
            return jwt.getClaims();
        } catch (RuntimeException untrusted) {
            Throwable cause = untrusted.getCause();
            LOG.warn("Teams support account id_token refused: {}, cause={}", untrusted.getClass().getSimpleName(),
                    cause == null ? "none" : cause.getClass().getSimpleName());
            return Map.of();
        }
    }

    private JwtDecoder idTokenDecoder(String expectedTenant, String clientId) {
        String jwks = jwksUrlOverride.isEmpty()
                ? AUTHORITY + encoded(expectedTenant) + "/discovery/v2.0/keys" : jwksUrlOverride;
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwks).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        OAuth2TokenValidator<Jwt> issuer = jwt -> {
            String tid = jwt.getClaimAsString("tid");
            boolean valid = tid != null && !tid.isBlank()
                    && (AUTHORITY + tid + "/v2.0").equals(jwt.getClaimAsString("iss"));
            return valid ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        };
        OAuth2TokenValidator<Jwt> audience = jwt -> jwt.getAudience() != null && jwt.getAudience().contains(clientId)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        OAuth2TokenValidator<Jwt> subject = jwt -> hasText(jwt.getClaimAsString("oid")) && jwt.getExpiresAt() != null
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(), issuer, audience, subject));
        return decoder;
    }

    /** The secret of the connection's application: its own one or the one of this server. */
    private String applicationSecretRef(UUID integrationId) {
        return integrations.findForProvider(IntegrationProvider.TEAMS).stream()
                .filter(row -> row.integrationId().equals(integrationId)).findFirst()
                .map(ProviderIntegrationCredentialLookup.CredentialReference::secretRef).orElse(defaultRef);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String redirectUrl() {
        return SupportAccountOAuth.callbackUrl(publicBaseUrl, IntegrationProvider.TEAMS);
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
