package com.unifiedsupportinbox.provider.whatsapp.internal;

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
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns durable WhatsApp inbound events into Case messages. A contact has one active Case at a time
 * (DEC-WHATSAPP-CHANNEL-001): a new message joins it, and after it is resolved the next message opens a new Case.
 */
@Component
class WhatsAppInboundWorker {

    static final int MAX_ATTEMPTS = 8;
    private final InboundEventStore events;
    private final InboundEventProcessor processor;
    private final InboundEventOutcomeStore outcomes;
    private final ChannelIngestionPolicy channels;
    private final ObjectProvider<InboundMessageCommandHandler> handlers;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    WhatsAppInboundWorker(InboundEventStore events, InboundEventProcessor processor, InboundEventOutcomeStore outcomes,
            ChannelIngestionPolicy channels, ObjectProvider<InboundMessageCommandHandler> handlers, ObjectMapper json,
            PlatformTransactionManager transactions, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.events = events;
        this.processor = processor;
        this.outcomes = outcomes;
        this.channels = channels;
        this.handlers = handlers;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
    }

    /** Processes every due WhatsApp event once; visible for tests. */
    int drain() {
        List<InboundEvent> due = tx.execute(status -> events.reserveDueForDispatch(WhatsAppWebhookService.PROVIDER, 50));
        if (due == null) return 0;
        for (InboundEvent event : due) {
            try {
                process(event.id());
            } catch (RuntimeException failure) {
                int attempts = events.findById(event.id()).map(InboundEvent::attempts).orElse(MAX_ATTEMPTS);
                if (attempts >= MAX_ATTEMPTS) {
                    events.moveToDlq(event.id(), "TRANSIENT", "WHATSAPP_PROCESSING_FAILED");
                } else {
                    events.scheduleRetry(event.id(), "WHATSAPP_PROCESSING_FAILED",
                            Duration.ofSeconds(Math.min(1800, 15L << Math.min(attempts, 7))));
                }
            }
        }
        return due.size();
    }

    void process(UUID eventId) {
        processor.process(eventId, "WHATSAPP_PROCESSING_FAILED", inbound -> {
            if (!WhatsAppWebhookService.PROVIDER.equals(inbound.provider())) return;
            Message message = decode(inbound);
            if (message == null) {
                outcomes.mark(inbound.id(), UNSUPPORTED_PROVIDER_EVENT);
                return;
            }
            ChannelIngestionPolicy.Decision channel = channels.resolve(inbound.integrationId(), message.from()).orElse(null);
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
            var body = body(inbound, message);
            handler.handle(new InboundMessageCommandHandler.Command(inbound.id(), inbound.integrationId(),
                    channel.channelId(), IntegrationProvider.WHATSAPP, inbound.externalEventId(), message.from(),
                    inbound.externalEventId(), null, message.from(), body.text(), Mutation.CREATE, message.sentAt(),
                    inbound.correlationId(), message.profileName() == null ? "+" + message.from() : message.profileName(), body.format()));
        });
    }

    /** The answered message is known to USI only when it belongs to the same conversation. */
    private com.unifiedsupportinbox.messaging.RichText.Body body(InboundEvent inbound, Message message) {
        var text = WhatsAppText.read(message.text());
        if (message.context() == null) return text.body();
        return jdbc.query("""
                SELECT COALESCE(m.author_name, u.display_name) AS author, m.body, m.body_format
                FROM messages m JOIN cases c ON c.id = m.case_id LEFT JOIN users u ON u.id = m.author_user_id
                WHERE c.integration_id = ? AND c.external_conversation_id = ? AND m.external_message_id = ?
                  AND m.deleted_at IS NULL LIMIT 1
                """, (row, index) -> text.quoting(row.getString("author"), com.unifiedsupportinbox.messaging.RichText.words(
                        row.getString("body"), com.unifiedsupportinbox.messaging.MessageBodyFormat.valueOf(row.getString("body_format")))),
                inbound.integrationId(), message.from(), message.context()).stream().findFirst().orElse(text).body();
    }

    private Message decode(InboundEvent inbound) {
        try {
            JsonNode root = json.readTree(inbound.payloadJson());
            if (root == null || !inbound.externalEventId().equals(root.path("whatsappMessage").asText(null))) return null;
            String from = root.path("from").asText(null);
            String text = root.path("text").asText(null);
            if (from == null || !from.matches("[0-9]{5,20}") || text == null || text.isBlank()) return null;
            return new Message(from, root.path("profileName").asText(null), text, Instant.parse(root.path("sentAt").asText()),
                    root.path("context").asText(null));
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private record Message(String from, String profileName, String text, Instant sentAt, String context) {}
}
