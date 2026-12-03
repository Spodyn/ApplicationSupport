package com.unifiedsupportinbox.mail.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM for the SMTP password and queued e-mail payloads. The key is derived from the
 * server-side instance key with a mail-specific context, so it is never stored in the database.
 * The purpose is bound as associated data: a payload ciphertext cannot be replayed as a password.
 */
@Component
class MailCredentialCipher implements com.unifiedsupportinbox.mail.MailSecretProtector {

    static final String SMTP_LOGIN = "smtp-password";
    static final String PAYLOAD = "mail-payload";

    private static final byte[] CONTEXT = "USI system mail credential v1".getBytes(StandardCharsets.US_ASCII);
    private static final int NONCE_SIZE = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    MailCredentialCipher(@Value("${usi.mail.credential-key:}") String mailKey,
            @Value("${usi.pagination.cursor-signing-key}") String instanceKey) {
        // A dedicated mail key wins; otherwise the instance key is used with a mail-specific context.
        String serverKey = mailKey == null || mailKey.isBlank() ? instanceKey : mailKey;
        if (serverKey == null || serverKey.isBlank()) throw new IllegalStateException("Mail credential key is not configured.");
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(serverKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] keyBytes = hmac.doFinal(CONTEXT);
            this.key = new SecretKeySpec(keyBytes, "AES");
            Arrays.fill(keyBytes, (byte) 0);
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("Mail credential cipher is unavailable.");
        }
    }

    @Override
    public byte[] protect(String purpose, byte[] plaintext) {
        return encrypt(purpose, plaintext);
    }

    @Override
    public byte[] reveal(String purpose, byte[] ciphertext) {
        return decrypt(purpose, ciphertext);
    }

    byte[] encrypt(String purpose, byte[] plaintext) {
        byte[] nonce = new byte[NONCE_SIZE];
        RANDOM.nextBytes(nonce);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, nonce, purpose).doFinal(plaintext);
            return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Mail credential encryption failed.");
        }
    }

    byte[] decrypt(String purpose, byte[] stored) {
        if (stored == null || stored.length <= NONCE_SIZE) throw new IllegalStateException("Stored mail credential is invalid.");
        try {
            return cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(stored, NONCE_SIZE), purpose)
                    .doFinal(stored, NONCE_SIZE, stored.length - NONCE_SIZE);
        } catch (GeneralSecurityException exception) {
            // A rotated instance key makes the stored value unreadable; the administrator re-enters it.
            throw new IllegalStateException("Stored mail credential cannot be decrypted.");
        }
    }

    private Cipher cipher(int mode, byte[] nonce, String purpose) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }
}
