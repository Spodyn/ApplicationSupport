package com.unifiedsupportinbox.provider.email.internal;

import static com.unifiedsupportinbox.InboundEventOutcomeStore.INACTIVE_CHANNEL;
import static com.unifiedsupportinbox.InboundEventOutcomeStore.UNMAPPED_CHANNEL;
import static com.unifiedsupportinbox.InboundEventOutcomeStore.UNSUPPORTED_PROVIDER_EVENT;

import com.unifiedsupportinbox.InboundEventOutcomeStore;
import com.unifiedsupportinbox.InboundEventProcessor;
import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.InboundEventStore.InboundEvent;
import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Mutation;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns durable e-mail inbound events into Case messages. A reply (In-Reply-To/References naming a known
 * message) joins that thread's Case, even when a colleague of the original sender answers; any other e-mail
 * starts a new thread and therefore a new Case.
 */
@Component
class EmailInboundWorker {

    static final int MAX_ATTEMPTS = 8;
    private final InboundEventStore events;
    private final InboundEventProcessor processor;
    private final InboundEventOutcomeStore outcomes;
    private final ChannelIngestionPolicy channels;
    private final ObjectProvider<InboundMessageCommandHandler> handlers;
    private final EmailThreadIndex threads;
    private final EmailAttachmentIntake attachments;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    EmailInboundWorker(InboundEventStore events, InboundEventProcessor processor, InboundEventOutcomeStore outcomes,
            ChannelIngestionPolicy channels, ObjectProvider<InboundMessageCommandHandler> handlers,
            EmailThreadIndex threads, EmailAttachmentIntake attachments, ObjectMapper json,
            PlatformTransactionManager transactions) {
        this.events = events;
        this.processor = processor;
        this.outcomes = outcomes;
        this.channels = channels;
        this.handlers = handlers;
        this.threads = threads;
        this.attachments = attachments;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
    }

    /** Processes every due e-mail event once; visible for tests. */
    int drain() {
        List<InboundEvent> due = tx.execute(status -> events.reserveDueForDispatch(EmailInboundIntake.PROVIDER, 50));
        if (due == null) return 0;
        for (InboundEvent event : due) {
            try {
                process(event.id());
            } catch (RuntimeException failure) {
                int attempts = events.findById(event.id()).map(InboundEvent::attempts).orElse(MAX_ATTEMPTS);
                if (attempts >= MAX_ATTEMPTS) {
                    events.moveToDlq(event.id(), "TRANSIENT", "EMAIL_PROCESSING_FAILED");
                } else {
                    events.scheduleRetry(event.id(), "EMAIL_PROCESSING_FAILED",
                            Duration.ofSeconds(Math.min(1800, 15L << Math.min(attempts, 7))));
                }
            }
        }
        return due.size();
    }

    void process(UUID eventId) {
        processor.process(eventId, "EMAIL_PROCESSING_FAILED", inbound -> {
            if (!EmailInboundIntake.PROVIDER.equals(inbound.provider())) return;
            Email email = decode(inbound);
            if (email == null) {
                outcomes.mark(inbound.id(), UNSUPPORTED_PROVIDER_EVENT);
                return;
            }
            // A reply joins the thread of the message it answers, routed to that thread's channel.
            EmailThreadIndex.Thread thread = threads.find(inbound.integrationId(), email.references()).orElse(null);
            String channelAddress = thread == null ? email.sender() : thread.channelAddress();
            String threadKey = thread == null ? email.messageKey() : thread.threadKey();
            ChannelIngestionPolicy.Decision channel = channels.resolve(inbound.integrationId(), channelAddress).orElse(null);
            if (channel == null && thread != null) {
                channelAddress = email.sender();
                threadKey = email.messageKey();
                thread = null;
                channel = channels.resolve(inbound.integrationId(), channelAddress).orElse(null);
            }
            if (channel == null) {
                outcomes.mark(inbound.id(), UNMAPPED_CHANNEL);
                return;
            }
            if (channel.ignoredForInbound()) {
                outcomes.markIgnoredByChannel(inbound.id());
                return;
            }
            if (!channel.active() || !channel.monitored()) {
                outcomes.mark(inbound.id(), channel.active() ? UNMAPPED_CHANNEL : INACTIVE_CHANNEL);
                return;
            }
            InboundMessageCommandHandler handler = handlers.getIfUnique();
            if (handler == null) throw new IllegalStateException("Inbound message handler is unavailable.");
            String body = thread == null && email.subject() != null
                    ? (email.text().isBlank() ? email.subject() : email.subject() + "\n\n" + email.text())
                    : email.text();
            var command = new InboundMessageCommandHandler.Command(inbound.id(), inbound.integrationId(),
                    channel.channelId(), IntegrationProvider.EMAIL, inbound.externalEventId(), channelAddress,
                    email.messageKey(), threadKey, email.sender(), body, Mutation.CREATE, email.receivedAt(),
                    inbound.correlationId(), email.senderName() == null ? email.sender() : email.senderName());
            var result = handler.handle(command);
            threads.record(inbound.integrationId(), email.messageKey(), threadKey, channelAddress,
                    thread == null ? email.subject() : thread.subject(), false);
            attachments.enqueue(inbound.integrationId(), email.uidValidity(), email.uid(), result,
                    command.correlationId(), email.attachments());
        });
    }

    private Email decode(InboundEvent inbound) {
        try {
            JsonNode root = json.readTree(inbound.payloadJson());
            if (root == null || !inbound.externalEventId().equals(root.path("emailMessage").asText(null))) return null;
            String sender = EmailAddresses.normalize(root.path("sender").asText(null));
            if (sender == null) return null;
            List<String> references = new ArrayList<>();
            root.path("references").forEach(node -> references.add(node.asText()));
            List<EmailAttachmentIntake.Part> parts = new ArrayList<>();
            root.path("attachments").forEach(node -> parts.add(new EmailAttachmentIntake.Part(node.path("part").asText(),
                    node.path("name").asText("attachment"), node.path("type").asText("application/octet-stream"),
                    node.path("size").asLong(0))));
            return new Email(inbound.externalEventId(), List.copyOf(references), sender,
                    root.path("senderName").asText(null), root.path("subject").asText(null), root.path("text").asText(""),
                    Instant.parse(root.path("receivedAt").asText()), root.path("uidValidity").asLong(),
                    root.path("uid").asLong(), List.copyOf(parts));
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private record Email(String messageKey, List<String> references, String sender, String senderName, String subject,
            String text, Instant receivedAt, long uidValidity, long uid, List<EmailAttachmentIntake.Part> attachments) {}
}
