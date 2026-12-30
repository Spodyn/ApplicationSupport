package com.unifiedsupportinbox;

import java.time.Duration;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Delivered outbox events are only a delivery record; Cases, Messages and the audit trail live elsewhere. */
@Component
final class OutboxCleanup {

    private static final Duration RETENTION = Duration.ofDays(7);

    private final OutboxEventStore events;

    OutboxCleanup(OutboxEventStore events) {
        this.events = events;
    }

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 300_000L)
    void removeDelivered() {
        events.deletePublishedBefore(RETENTION, 1_000);
    }
}
