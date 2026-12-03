package com.unifiedsupportinbox.provider.slack.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup.CredentialReference;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Best-effort Slack user display names for authors and {@code <@U…>} mentions.
 *
 * <p>{@link #prefetch} performs provider HTTP and must run before the inbound database transaction.
 * {@link #cachedName} only reads memory, so normalization inside the transaction never calls Slack.
 * A failed or disabled lookup keeps the raw identifier instead of blocking ingestion.
 */
@Component
class SlackUserDirectory {

    private static final Logger LOGGER = LoggerFactory.getLogger(SlackUserDirectory.class);
    static final Pattern USER_MENTION = Pattern.compile("<@([UW][A-Z0-9]{2,40})(?:\\|[^>]*)?>");
    private static final Duration FOUND_TTL = Duration.ofHours(6);
    private static final Duration MISSING_TTL = Duration.ofMinutes(10);
    private static final int MAX_LOOKUPS_PER_EVENT = 20;
    private static final int MAX_ENTRIES = 20_000;

    private final ProviderIntegrationCredentialLookup integrations;
    private final ConfiguredProviderSecretResolver secrets;
    private final SlackUserLookupClient lookup;
    private final boolean enabled;
    private final Clock clock;
    private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();

    @Autowired
    SlackUserDirectory(
            ProviderIntegrationCredentialLookup integrations,
            ConfiguredProviderSecretResolver secrets,
            SlackUserLookupClient lookup,
            @Value("${usi.providers.slack.user-directory.enabled:true}") boolean enabled) {
        this(integrations, secrets, lookup, enabled, Clock.systemUTC());
    }

    SlackUserDirectory(
            ProviderIntegrationCredentialLookup integrations,
            ConfiguredProviderSecretResolver secrets,
            SlackUserLookupClient lookup,
            boolean enabled,
            Clock clock) {
        this.integrations = integrations;
        this.secrets = secrets;
        this.lookup = lookup;
        this.enabled = enabled;
        this.clock = clock;
    }

    /** Resolves unknown authors and mentions of one Slack callback. Never throws. */
    void prefetch(UUID integrationId, JsonNode event) {
        if (!enabled || integrationId == null || event == null) return;
        Set<String> wanted = new LinkedHashSet<>();
        collect(event, wanted);
        collect(event.path("message"), wanted);
        wanted.removeIf(id -> fresh(integrationId, id));
        if (wanted.isEmpty()) return;
        byte[] token = null;
        try {
            CredentialReference integration = integrations.findForProvider(IntegrationProvider.SLACK).stream()
                    .filter(reference -> reference.integrationId().equals(integrationId))
                    .findFirst().orElse(null);
            if (integration == null) return;
            token = secrets.resolve(integration.secretRef(), SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE)
                    .orElse(null);
            if (token == null) return;
            int lookups = 0;
            for (String userId : wanted) {
                if (++lookups > MAX_LOOKUPS_PER_EVENT) break;
                Optional<String> name = lookup.displayName(token, userId);
                remember(integrationId, userId, name.orElse(null));
            }
        } catch (RuntimeException failure) {
            LOGGER.warn("Slack user lookup failed; integrationId={}, reason={}", integrationId, failure.getClass().getSimpleName());
        } finally {
            if (token != null) Arrays.fill(token, (byte) 0);
        }
    }

    Optional<String> cachedName(UUID integrationId, String userId) {
        if (integrationId == null || userId == null) return Optional.empty();
        Entry entry = cache.get(key(integrationId, userId));
        return entry == null ? Optional.empty() : Optional.ofNullable(entry.name());
    }

    private void collect(JsonNode message, Set<String> wanted) {
        if (message == null || !message.isObject()) return;
        String author = message.path("user").asText("");
        boolean hasProfile = !message.path("user_profile").path("display_name").asText("").isBlank()
                || !message.path("user_profile").path("real_name").asText("").isBlank();
        if (!author.isBlank() && !hasProfile) wanted.add(author);
        Matcher mentions = USER_MENTION.matcher(message.path("text").asText(""));
        while (mentions.find()) wanted.add(mentions.group(1));
    }

    private boolean fresh(UUID integrationId, String userId) {
        Entry entry = cache.get(key(integrationId, userId));
        return entry != null && entry.expiresAt().isAfter(clock.instant());
    }

    private void remember(UUID integrationId, String userId, String name) {
        if (cache.size() >= MAX_ENTRIES) cache.clear();
        String safe = name == null || name.isBlank() || name.length() > 200 ? null : name.strip();
        Instant expiresAt = clock.instant().plus(safe == null ? MISSING_TTL : FOUND_TTL);
        Entry previous = cache.get(key(integrationId, userId));
        // Keep a known name when a later lookup only failed transiently.
        if (safe == null && previous != null && previous.name() != null) safe = previous.name();
        cache.put(key(integrationId, userId), new Entry(safe, expiresAt));
    }

    private static String key(UUID integrationId, String userId) {
        return integrationId + ":" + userId;
    }

    private record Entry(String name, Instant expiresAt) { }
}
