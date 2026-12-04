package com.unifiedsupportinbox.provider.discord.internal;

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

/** Turns durable Discord inbound events into Case messages; only channels an administrator turned on are read. */
@Component
class DiscordInboundWorker {

    static final int MAX_ATTEMPTS = 8;
    private final InboundEventStore events;
    private final InboundEventProcessor processor;
    private final InboundEventOutcomeStore outcomes;
    private final ChannelIngestionPolicy channels;
    private final ObjectProvider<InboundMessageCommandHandler> handlers;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    DiscordInboundWorker(InboundEventStore events, InboundEventProcessor processor, InboundEventOutcomeStore outcomes,
            ChannelIngestionPolicy channels, ObjectProvider<InboundMessageCommandHandler> handlers, ObjectMapper json,
            PlatformTransactionManager transactions) {
        this.events = events;
        this.processor = processor;
        this.outcomes = outcomes;
        this.channels = channels;
        this.handlers = handlers;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
    }

    /** Processes every due Discord event once; visible for tests. */
    int drain() {
        List<InboundEvent> due = tx.execute(status -> events.reserveDueForDispatch(DiscordInboundIntake.PROVIDER, 50));
        if (due == null) return 0;
        for (InboundEvent event : due) {
            try {
                process(event.id());
            } catch (RuntimeException failure) {
                int attempts = events.findById(event.id()).map(InboundEvent::attempts).orElse(MAX_ATTEMPTS);
                if (attempts >= MAX_ATTEMPTS) {
                    events.moveToDlq(event.id(), "TRANSIENT", "DISCORD_PROCESSING_FAILED");
                } else {
                    events.scheduleRetry(event.id(), "DISCORD_PROCESSING_FAILED",
                            Duration.ofSeconds(Math.min(1800, 15L << Math.min(attempts, 7))));
                }
            }
        }
        return due.size();
    }

    void process(UUID eventId) {
        processor.process(eventId, "DISCORD_PROCESSING_FAILED", inbound -> {
            if (!DiscordInboundIntake.PROVIDER.equals(inbound.provider())) return;
            Message message = decode(inbound);
            if (message == null) {
                outcomes.mark(inbound.id(), UNSUPPORTED_PROVIDER_EVENT);
                return;
            }
            ChannelIngestionPolicy.Decision channel = channels.resolve(inbound.integrationId(), message.channel()).orElse(null);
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
            handler.handle(new InboundMessageCommandHandler.Command(inbound.id(), inbound.integrationId(),
                    channel.channelId(), IntegrationProvider.DISCORD, inbound.externalEventId(), message.channel(),
                    inbound.externalEventId(), message.threadKey(), message.authorId(), message.text(), Mutation.CREATE,
                    message.sentAt(), inbound.correlationId(), message.authorName() == null ? message.authorId() : message.authorName()));
        });
    }

    private Message decode(InboundEvent inbound) {
        try {
            JsonNode root = json.readTree(inbound.payloadJson());
            if (root == null || !inbound.externalEventId().equals(root.path("discordMessage").asText(null))) return null;
            String channel = DiscordGatewayProtocol.snowflake(root.path("channel"));
            String threadKey = DiscordGatewayProtocol.snowflake(root.path("threadKey"));
            String author = DiscordGatewayProtocol.snowflake(root.path("authorId"));
            String text = root.path("text").asText(null);
            if (channel == null || threadKey == null || author == null || text == null || text.isBlank()) return null;
            return new Message(channel, threadKey, author, root.path("authorName").asText(null), text,
                    Instant.parse(root.path("sentAt").asText()));
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private record Message(String channel, String threadKey, String authorId, String authorName, String text, Instant sentAt) {}
}
