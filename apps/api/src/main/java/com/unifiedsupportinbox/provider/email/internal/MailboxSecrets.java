package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.mail.MailSecretProtector;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.stereotype.Component;

/** Encrypts and reveals the mailbox password; plaintext only lives in short-lived arrays that are wiped. */
@Component
class MailboxSecrets {

    private final MailSecretProtector protector;

    MailboxSecrets(MailSecretProtector protector) {
        this.protector = protector;
    }

    byte[] protect(char[] password) {
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] raw = Arrays.copyOf(encoded.array(), encoded.limit());
        Arrays.fill(encoded.array(), (byte) 0);
        try {
            return protector.protect(MailSecretProtector.MAILBOX_LOGIN, raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    /** Throws {@link IllegalStateException} when the stored value cannot be decrypted (rotated key). */
    char[] reveal(Mailbox mailbox) {
        byte[] raw = protector.reveal(MailSecretProtector.MAILBOX_LOGIN, mailbox.passwordCiphertext());
        try {
            CharBuffer chars = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(raw));
            char[] password = Arrays.copyOf(chars.array(), chars.limit());
            Arrays.fill(chars.array(), '\0');
            return password;
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }
}
