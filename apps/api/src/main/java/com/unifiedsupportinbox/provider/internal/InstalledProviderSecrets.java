package com.unifiedsupportinbox.provider.internal;

import com.unifiedsupportinbox.mail.MailSecretProtector;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Encrypted store for credentials a provider issued through its own install flow (for example the
 * Slack OAuth bot token). Values are bound to the "provider-installed-secret" purpose, so they cannot be
 * revealed as a mailbox password or mail payload.
 */
@Component
public class InstalledProviderSecrets {

    public static final String PREFIX = "installed/";
    static final String PURPOSE = "provider-installed-secret";

    private final JdbcClient jdbc;
    private final MailSecretProtector protector;

    public InstalledProviderSecrets(JdbcClient jdbc, MailSecretProtector protector) {
        this.jdbc = jdbc;
        this.protector = protector;
    }

    public static boolean installed(String secretRef) {
        return secretRef != null && secretRef.startsWith(PREFIX);
    }

    /** Stores (or replaces) one credential; the caller wipes {@code plaintext} afterwards. */
    public void store(String secretRef, String key, byte[] plaintext) {
        if (!installed(secretRef)) throw new IllegalArgumentException("Installed secret references start with installed/.");
        byte[] ciphertext = protector.protect(PURPOSE, plaintext);
        jdbc.sql("""
                INSERT INTO provider_installed_secrets (secret_ref, credential_key, ciphertext, updated_at)
                VALUES (:ref, :key, :ciphertext, now())
                ON CONFLICT (secret_ref, credential_key) DO UPDATE SET ciphertext = EXCLUDED.ciphertext, updated_at = now()
                """).param("ref", secretRef).param("key", key).param("ciphertext", ciphertext).update();
    }

    public void remove(String secretRef, String key) {
        jdbc.sql("DELETE FROM provider_installed_secrets WHERE secret_ref = :ref AND credential_key = :key")
                .param("ref", secretRef).param("key", key).update();
    }

    Optional<byte[]> reveal(String secretRef, String key) {
        Optional<byte[]> stored = jdbc.sql("SELECT ciphertext FROM provider_installed_secrets WHERE secret_ref = :ref AND credential_key = :key")
                .param("ref", secretRef).param("key", key).query(byte[].class).optional();
        if (stored.isEmpty()) return Optional.empty();
        try {
            return Optional.of(protector.reveal(PURPOSE, stored.get()));
        } catch (IllegalStateException rotatedKey) {
            // A rotated instance key makes the value unreadable: report it as missing so health shows "Wymaga uwagi".
            return Optional.empty();
        } finally {
            Arrays.fill(stored.get(), (byte) 0);
        }
    }
}
