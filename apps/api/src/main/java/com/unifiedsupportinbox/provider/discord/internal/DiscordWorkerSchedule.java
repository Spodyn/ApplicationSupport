package com.unifiedsupportinbox.provider.discord.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Schedules Discord intake; disabled in tests, which drive the worker directly. */
@Component
@ConditionalOnProperty(name = "usi.discord.inbound-worker.enabled", havingValue = "true")
class DiscordWorkerSchedule {

    private final DiscordInboundWorker inbound;

    DiscordWorkerSchedule(DiscordInboundWorker inbound) {
        this.inbound = inbound;
    }

    @Scheduled(fixedDelayString = "${usi.discord.inbound-worker.tick:2s}")
    void inbound() {
        inbound.drain();
    }
}
