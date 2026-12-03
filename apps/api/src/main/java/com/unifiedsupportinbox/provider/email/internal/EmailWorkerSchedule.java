package com.unifiedsupportinbox.provider.email.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Schedules e-mail intake and attachment transfer; disabled in tests, which drive the workers directly. */
@Component
@ConditionalOnProperty(name = "usi.email.inbound-worker.enabled", havingValue = "true")
class EmailWorkerSchedule {

    private final EmailInboundWorker inbound;
    private final EmailAttachmentWorker attachments;

    EmailWorkerSchedule(EmailInboundWorker inbound, EmailAttachmentWorker attachments) {
        this.inbound = inbound;
        this.attachments = attachments;
    }

    @Scheduled(fixedDelayString = "${usi.email.inbound-worker.tick:2s}")
    void inbound() {
        inbound.drain();
    }

    @Scheduled(fixedDelayString = "${usi.email.inbound-worker.tick:2s}")
    void attachments() {
        for (int handled = 0; handled < 10 && attachments.processNext(); handled++) {
            // Each call transfers at most one attachment.
        }
    }
}
