package com.unifiedsupportinbox.mail;

/**
 * AES-GCM protection for mail credentials stored by other modules (for example an IMAP/SMTP support
 * mailbox). The purpose is bound as associated data, so a ciphertext created for one purpose cannot be
 * revealed under another. The key never leaves the server and is never stored in the database.
 */
public interface MailSecretProtector {

    String MAILBOX_LOGIN = "mailbox-password";

    byte[] protect(String purpose, byte[] plaintext);

    /** Throws {@link IllegalStateException} when the ciphertext cannot be read (for example after key rotation). */
    byte[] reveal(String purpose, byte[] ciphertext);
}
