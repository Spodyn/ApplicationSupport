package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailSettings;

/** Remote mail boundary. Implementations are called only outside database transactions. */
interface MailTransport {

    /** Returns the provider/RFC 5322 message id of the accepted message. */
    String send(MailSettings settings, char[] password, OutgoingMail mail) throws MailTransportException;

    record OutgoingMail(String recipient, String subject, String text, String html) {
    }

    final class MailTransportException extends Exception {
        private final String code;
        private final boolean permanent;

        MailTransportException(String code, boolean permanent) {
            super(code);
            this.code = code;
            this.permanent = permanent;
        }

        String code() {
            return code;
        }

        boolean permanent() {
            return permanent;
        }
    }
}
