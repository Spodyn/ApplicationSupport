package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.InboundEventStore.InboundEvent;
import com.unifiedsupportinbox.OutboxEventStore;
import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.integration.IntegrationHealthReporter;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TelegramInboundDeliveryService {
    static final String OUTBOX_TYPE = "telegram.inbound.received";
    private final InboundEventStore inboundEvents;
    private final OutboxEventStore outbox;
    private final ChannelIngestionPolicy channels;
    private final IntegrationHealthReporter health;

    TelegramInboundDeliveryService(InboundEventStore inboundEvents, OutboxEventStore outbox,
            ChannelIngestionPolicy channels, IntegrationHealthReporter health) {
        this.inboundEvents = inboundEvents;
        this.outbox = outbox;
        this.channels = channels;
        this.health = health;
    }

    @Transactional
    void acceptMessage(UUID integrationId, String chatId, Instant occurredAt,
            String updateId, String payloadJson, String correlationId) {
        if (channels.lockTelegramRoute(integrationId, chatId)
                .filter(route -> route.accepts(occurredAt)).isPresent()) {
            persistAndWake(integrationId, updateId, payloadJson, correlationId);
        }
    }

    @Transactional
    InboundEvent persistAndWake(UUID integrationId, String updateId, String payloadJson, String correlationId) {
        InboundEvent event = inboundEvents.persistAuthenticated(
                "TELEGRAM", integrationId, updateId, payloadJson, correlationId);
        health.providerEventReceived(integrationId, Instant.now());
        if (inboundEvents.reserveWake(event.id())) {
            outbox.append(
                    OUTBOX_TYPE,
                    "inbound_event",
                    event.id(),
                    "{\"inboundEventId\":\"" + event.id() + "\"}",
                    event.correlationId());
        }
        return inboundEvents.findById(event.id()).orElseThrow();
    }
}
