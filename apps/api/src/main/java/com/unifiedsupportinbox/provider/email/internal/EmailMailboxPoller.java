package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.integration.IntegrationHealthReporter;
import com.unifiedsupportinbox.integration.IntegrationHealthReporter.FailureKind;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Leased;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import com.unifiedsupportinbox.provider.email.internal.ImapGateway.Batch;
import com.unifiedsupportinbox.provider.email.internal.ImapGateway.Fetched;
import com.unifiedsupportinbox.provider.email.internal.ImapGateway.ImapException;
import java.time.Duration;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Polls enabled support mailboxes. A mailbox is leased with SKIP LOCKED so several application instances
 * never read the same mailbox at once; IMAP runs outside any transaction, each e-mail is accepted in its own
 * transaction and the UID cursor only advances after the batch was durably stored.
 */
@Component
@ConditionalOnProperty(name = "usi.email.poller.enabled", havingValue = "true")
class EmailMailboxPoller {

    private static final Logger LOG = LoggerFactory.getLogger(EmailMailboxPoller.class);
    private static final Duration LEASE = Duration.ofMinutes(3);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(30);

    private final EmailMailboxRepository mailboxes;
    private final ImapGateway imap;
    private final EmailInboundIntake intake;
    private final MailboxSecrets secrets;
    private final IntegrationHealthReporter health;
    private final Duration interval;

    EmailMailboxPoller(EmailMailboxRepository mailboxes, ImapGateway imap, EmailInboundIntake intake,
            MailboxSecrets secrets, IntegrationHealthReporter health,
            @Value("${usi.email.poller.interval:60s}") Duration interval) {
        this.mailboxes = mailboxes;
        this.imap = imap;
        this.intake = intake;
        this.secrets = secrets;
        this.health = health;
        this.interval = interval;
    }

    @Scheduled(fixedDelayString = "${usi.email.poller.tick:5s}")
    void tick() {
        for (int handled = 0; handled < 10; handled++) {
            Leased leased = mailboxes.claimDue(LEASE).orElse(null);
            if (leased == null) return;
            pollOnce(leased);
        }
    }

    /** Polls one leased mailbox; visible for tests. */
    void pollOnce(Leased leased) {
        Mailbox mailbox = leased.mailbox();
        char[] password;
        try {
            password = secrets.reveal(mailbox);
        } catch (IllegalStateException unreadable) {
            fail(leased, "MAILBOX_PASSWORD_UNREADABLE", true);
            return;
        }
        try {
            Batch batch = imap.poll(mailbox, password);
            for (Fetched fetched : batch.messages()) {
                if (fetched.email().automated() || fetched.email().senderAddress() == null) continue;
                intake.accept(mailbox, batch.uidValidity(), fetched);
                health.providerEventReceived(mailbox.integrationId(), fetched.receivedAt());
            }
            if (batch.validityChanged() || mailbox.uidValidity() == null) {
                mailboxes.resetValidity(mailbox.integrationId(), leased.lease(), batch.uidValidity(), batch.cursor());
            } else {
                mailboxes.advance(mailbox.integrationId(), leased.lease(), batch.uidValidity(), batch.cursor());
            }
            if (batch.malformed() > 0) LOG.warn("Skipped {} malformed e-mail(s) in mailbox {}", batch.malformed(), mailbox.integrationId());
            boolean more = batch.messages().size() + batch.malformed() >= ImapGateway.BATCH;
            if (mailbox.lastErrorCode() != null) health.providerRecovered(mailbox.integrationId());
            mailboxes.release(mailbox.integrationId(), leased.lease(), more ? Duration.ZERO : interval, null);
        } catch (ImapException failure) {
            fail(leased, failure.code, failure.permanent);
        } catch (RuntimeException failure) {
            LOG.warn("E-mail polling failed for mailbox {}", mailbox.integrationId(), failure);
            fail(leased, "EMAIL_POLL_FAILED", false);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private void fail(Leased leased, String code, boolean permanent) {
        int failures = mailboxes.failures(leased.mailbox().integrationId());
        long seconds = Math.min(MAX_BACKOFF.toSeconds(), interval.toSeconds() * (1L << Math.min(failures, 5)));
        mailboxes.release(leased.mailbox().integrationId(), leased.lease(), Duration.ofSeconds(seconds), code);
        health.providerFailure(leased.mailbox().integrationId(), code,
                permanent ? FailureKind.DISCONNECTED : FailureKind.DEGRADED);
    }
}
