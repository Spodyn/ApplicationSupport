package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import com.unifiedsupportinbox.provider.email.internal.SmtpReplySender.Outgoing;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentQuarantinedException;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends an agent reply as an e-mail in the customer's thread: same subject ("Re: …"), In-Reply-To and
 * References naming the thread, a Message-ID derived from the delivery idempotency key and only CLEAN
 * attachments. Editing or deleting a sent e-mail is not possible, so mutations stay unsupported.
 */
@Component
class EmailMessageDeliveryProvider implements MessageDeliveryProvider {

    private final EmailMailboxRepository mailboxes;
    private final MailboxSecrets secrets;
    private final EmailThreadIndex threads;
    private final SmtpReplySender smtp;
    private final ChannelIngestionPolicy channels;
    private final AttachmentMetadataCatalog attachments;
    private final ObjectProvider<AttachmentObjectStorage> objects;
    private final ObjectProvider<AttachmentSecurityService> scanner;
    private final TransactionTemplate tx;

    EmailMessageDeliveryProvider(EmailMailboxRepository mailboxes, MailboxSecrets secrets, EmailThreadIndex threads,
            SmtpReplySender smtp, ChannelIngestionPolicy channels, AttachmentMetadataCatalog attachments,
            ObjectProvider<AttachmentObjectStorage> objects, ObjectProvider<AttachmentSecurityService> scanner,
            PlatformTransactionManager transactions) {
        this.mailboxes = mailboxes;
        this.secrets = secrets;
        this.threads = threads;
        this.smtp = smtp;
        this.channels = channels;
        this.attachments = attachments;
        this.objects = objects;
        this.scanner = scanner;
        this.tx = new TransactionTemplate(transactions);
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.EMAIL;
    }

    @Override
    public DeliveryResult deliver(DeliveryCommand command) {
        if (command.acceptedBodyRef() != null) return DeliveryResult.sent(command.acceptedBodyRef());
        Mailbox mailbox = mailboxes.find(command.integrationId()).orElse(null);
        if (mailbox == null) return DeliveryResult.permanentFailure("EMAIL_MAILBOX_REMOVED");
        if (!"ENABLED".equals(mailbox.status())) return DeliveryResult.permanentFailure("EMAIL_MAILBOX_DISABLED");
        String recipient = EmailAddresses.normalize(command.externalConversationId());
        if (recipient == null) return DeliveryResult.permanentFailure("EMAIL_INVALID_RECIPIENT");
        boolean monitored = Boolean.TRUE.equals(tx.execute(status -> channels.resolve(command.integrationId(), recipient)
                .filter(ChannelIngestionPolicy.Decision::monitored).isPresent()));
        if (!monitored) return DeliveryResult.permanentFailure("EMAIL_CHANNEL_UNMONITORED");

        String threadKey = command.externalThreadKey();
        String subject = threadKey == null ? null : threads.byThread(command.integrationId(), threadKey)
                .map(EmailThreadIndex.Thread::subject).orElse(null);
        List<String> chain = threadKey == null ? List.of() : threads.chain(command.integrationId(), threadKey, 20);
        String messageKey = messageKey(command.idempotencyKey(), mailbox.address());
        if (threadKey != null) {
            // Recorded before sending: the customer's answer to this e-mail must find the thread even if it
            // arrives before the delivery outcome is stored.
            tx.executeWithoutResult(status -> threads.record(command.integrationId(), messageKey, threadKey,
                    recipient, subject, true));
        }

        List<SmtpReplySender.File> files = new ArrayList<>();
        var catalog = attachments.findByMessageId(command.messageId());
        if (!catalog.isEmpty()) {
            var store = objects.getIfUnique();
            var security = scanner.getIfUnique();
            if (store == null || security == null) return DeliveryResult.transientFailure("ATTACHMENT_STORAGE_UNAVAILABLE", null);
            try {
                for (var attachment : catalog) {
                    var clean = security.requireClean(attachment.id());
                    files.add(new SmtpReplySender.File(clean.originalFilename(), clean.contentType(),
                            () -> store.open(clean.storageKey())));
                }
            } catch (AttachmentQuarantinedException rejected) {
                return DeliveryResult.permanentFailure("ATTACHMENT_NOT_CLEAN");
            }
        }

        char[] password;
        try {
            password = secrets.reveal(mailbox);
        } catch (IllegalStateException unreadable) {
            return DeliveryResult.permanentFailure("MAILBOX_PASSWORD_UNREADABLE");
        }
        try {
            String inReplyTo = chain.isEmpty() ? null : chain.getLast();
            smtp.send(mailbox, password, new Outgoing(recipient, replySubject(subject), command.body() == null ? "" : com.unifiedsupportinbox.messaging.RichText.words(command.body(), command.bodyFormat()),
                    messageKey, inReplyTo, chain, files));
            command.recordAcceptedBody().accept(messageKey);
            return DeliveryResult.sent(messageKey);
        } catch (SmtpReplySender.SendException failure) {
            return failure.permanent
                    ? DeliveryResult.permanentFailure(failure.code)
                    : DeliveryResult.transientFailure(failure.code, Duration.ofSeconds(30));
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    static String replySubject(String subject) {
        if (subject == null || subject.isBlank()) return "Re: Support";
        return subject.regionMatches(true, 0, "re:", 0, 3) ? subject : "Re: " + subject;
    }

    /** Stable per logical message, so a retried delivery reuses the same Message-ID. */
    static String messageKey(String idempotencyKey, String mailboxAddress) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(idempotencyKey.getBytes(StandardCharsets.UTF_8));
            String domain = mailboxAddress.substring(mailboxAddress.indexOf('@') + 1);
            return "usi." + HexFormat.of().formatHex(digest, 0, 16) + "@" + domain;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
