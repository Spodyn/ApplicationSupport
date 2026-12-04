package com.unifiedsupportinbox.provider.whatsapp.internal;

import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Write-only WhatsApp credentials, encrypted in the installed-secret store under {@code installed/whatsapp/<number>}:
 * the system-user access token, the Meta app secret (webhook signatures) and the server-generated verify token.
 */
@Component
class WhatsAppSecrets {

    static final String ACCESS_TOKEN_NAME = "access-token";
    static final String APP_SECRET_NAME = "app-secret";
    static final String VERIFY_TOKEN_NAME = "verify-token";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final InstalledProviderSecrets store;
    private final ConfiguredProviderSecretResolver resolver;

    WhatsAppSecrets(InstalledProviderSecrets store, ConfiguredProviderSecretResolver resolver) {
        this.store = store;
        this.resolver = resolver;
    }

    static String reference(String phoneNumberId) {
        return InstalledProviderSecrets.PREFIX + "whatsapp/" + phoneNumberId;
    }

    void store(String secretRef, String key, byte[] value) {
        store.store(secretRef, key, value);
    }

    /** Creates the webhook verify token once; the administrator copies it into the Meta app. */
    String ensureVerifyToken(String secretRef) {
        return text(secretRef, VERIFY_TOKEN_NAME).orElseGet(() -> {
            byte[] random = new byte[24];
            RANDOM.nextBytes(random);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            store.store(secretRef, VERIFY_TOKEN_NAME, token.getBytes(StandardCharsets.US_ASCII));
            return token;
        });
    }

    Optional<byte[]> resolve(String secretRef, String key) {
        return resolver.resolve(secretRef, key);
    }

    boolean present(String secretRef, String key) {
        Optional<byte[]> value = resolver.resolve(secretRef, key);
        value.ifPresent(bytes -> java.util.Arrays.fill(bytes, (byte) 0));
        return value.isPresent();
    }

    Optional<String> text(String secretRef, String key) {
        return resolver.resolve(secretRef, key).map(bytes -> {
            try {
                return new String(bytes, StandardCharsets.UTF_8);
            } finally {
                java.util.Arrays.fill(bytes, (byte) 0);
            }
        });
    }
}
