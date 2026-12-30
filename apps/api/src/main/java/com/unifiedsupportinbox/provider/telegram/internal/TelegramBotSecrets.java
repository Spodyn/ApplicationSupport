package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Write-only bot credentials, encrypted under {@code installed/telegram/<bot id>}. */
@Component
class TelegramBotSecrets {

    static final String STORED_ENTRY = "telegram-bot-token";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final InstalledProviderSecrets store;
    private final ConfiguredProviderSecretResolver resolver;

    TelegramBotSecrets(InstalledProviderSecrets store, ConfiguredProviderSecretResolver resolver) {
        this.store = store;
        this.resolver = resolver;
    }

    static String reference(long botId) {
        return InstalledProviderSecrets.PREFIX + "telegram/" + botId;
    }

    static String newWebhookSecret() {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    void store(String secretRef, String token, String webhookSecret) {
        store.store(secretRef, STORED_ENTRY, token.getBytes(StandardCharsets.US_ASCII));
        store.store(secretRef, TelegramWebhookAuthenticator.WEBHOOK_SECRET_FILE, webhookSecret.getBytes(StandardCharsets.US_ASCII));
    }

    Optional<String> token(String secretRef) {
        return text(secretRef, STORED_ENTRY);
    }

    Optional<String> webhookSecret(String secretRef) {
        return text(secretRef, TelegramWebhookAuthenticator.WEBHOOK_SECRET_FILE);
    }

    private Optional<String> text(String secretRef, String key) {
        return resolver.resolve(secretRef, key).map(bytes -> {
            try {
                return new String(bytes, StandardCharsets.US_ASCII);
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        });
    }
}
