package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import org.springframework.stereotype.Component;

/** Non-mutating IMAP login/folder check followed by an SMTP login check. */
@Component
class MailboxProbe {

    record Result(boolean imapOk, boolean smtpOk, String errorCode) {}

    private final ImapGateway imap;
    private final SmtpReplySender smtp;

    MailboxProbe(ImapGateway imap, SmtpReplySender smtp) {
        this.imap = imap;
        this.smtp = smtp;
    }

    Result probe(Mailbox mailbox, char[] password) {
        String error = null;
        boolean imapOk = false;
        boolean smtpOk = false;
        try {
            imap.test(mailbox, password);
            imapOk = true;
        } catch (ImapGateway.ImapException failure) {
            error = failure.code;
        }
        try {
            smtp.test(mailbox, password);
            smtpOk = true;
        } catch (SmtpReplySender.SendException failure) {
            if (error == null) error = failure.code;
        }
        return new Result(imapOk, smtpOk, error);
    }
}
