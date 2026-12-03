package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.integration.IntegrationConnectionTester;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import java.util.Arrays;
import org.springframework.stereotype.Component;

/** The generic "Test connection" action for a mailbox: IMAP login and folder, then SMTP login. */
@Component
class EmailConnectionTester implements IntegrationConnectionTester {

    private final EmailMailboxRepository mailboxes;
    private final MailboxSecrets secrets;
    private final MailboxProbe probe;

    EmailConnectionTester(EmailMailboxRepository mailboxes, MailboxSecrets secrets, MailboxProbe probe) {
        this.mailboxes = mailboxes;
        this.secrets = secrets;
        this.probe = probe;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.EMAIL;
    }

    @Override
    public Result test(Request request) {
        var mailbox = mailboxes.find(request.integrationId()).orElse(null);
        if (mailbox == null) return new Result(Outcome.UNAVAILABLE, "EMAIL_MAILBOX_REMOVED");
        char[] password;
        try {
            password = secrets.reveal(mailbox);
        } catch (IllegalStateException unreadable) {
            return new Result(Outcome.UNAUTHORIZED, "MAILBOX_PASSWORD_UNREADABLE");
        }
        try {
            var result = probe.probe(mailbox, password);
            if (result.errorCode() == null) return Result.success();
            String code = result.errorCode();
            if (code.endsWith("_AUTH_FAILED")) return new Result(Outcome.UNAUTHORIZED, code);
            if (code.endsWith("_TIMEOUT")) return new Result(Outcome.TIMEOUT, code);
            return new Result(Outcome.UNAVAILABLE, code);
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
