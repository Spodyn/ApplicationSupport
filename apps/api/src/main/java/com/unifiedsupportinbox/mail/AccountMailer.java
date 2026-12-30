package com.unifiedsupportinbox.mail;

import java.time.Instant;
import java.util.UUID;

/**
 * Queues account e-mail (password reset, invitation) in the caller's transaction. The one-time
 * token is encrypted at rest and erased once the e-mail reaches a terminal state; the SMTP call
 * itself happens later in the mail worker, never inside the caller's transaction.
 */
public interface AccountMailer {

    /** Whether an administrator has enabled the system mail transport. */
    boolean available();

    /** Returns {@code false} without queuing anything when system mail is disabled. */
    boolean queue(AccountEmail email);

    enum Kind {
        PASSWORD_RESET,
        INVITATION,
        /** DEC-COMPANY-DELETION-001: {@code displayName} is the company, {@code rawToken} the six digits. */
        COMPANY_DELETION_CODE
    }

    record AccountEmail(Kind kind, UUID userId, String recipient, String displayName, String rawToken, Instant expiresAt) {
    }
}
