package com.unifiedsupportinbox.provider.whatsapp.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Schedules WhatsApp intake; disabled in tests, which drive the worker directly. */
@Component
@ConditionalOnProperty(name = "usi.whatsapp.inbound-worker.enabled", havingValue = "true")
class WhatsAppWorkerSchedule {

    private final WhatsAppInboundWorker inbound;

    WhatsAppWorkerSchedule(WhatsAppInboundWorker inbound) {
        this.inbound = inbound;
    }

    @Scheduled(fixedDelayString = "${usi.whatsapp.inbound-worker.tick:2s}")
    void inbound() {
        inbound.drain();
    }
}
