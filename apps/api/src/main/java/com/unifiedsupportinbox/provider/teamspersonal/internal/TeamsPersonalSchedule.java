package com.unifiedsupportinbox.provider.teamspersonal.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Keeps personal Teams accounts connected and processes their messages; disabled in tests, which drive both directly. */
@Component
@ConditionalOnProperty(name = "usi.teams-personal.worker.enabled", havingValue = "true")
class TeamsPersonalSchedule {

    private final TeamsPersonalAccounts accounts;
    private final TeamsPersonalInbound inbound;
    private final TeamsPersonalImages images;

    TeamsPersonalSchedule(TeamsPersonalAccounts accounts, TeamsPersonalInbound inbound, TeamsPersonalImages images) {
        this.accounts = accounts;
        this.inbound = inbound;
        this.images = images;
    }

    @Scheduled(fixedDelayString = "${usi.teams-personal.worker.account-tick:5s}")
    void accounts() {
        accounts.tick();
    }

    @Scheduled(fixedDelayString = "${usi.teams-personal.worker.tick:2s}")
    void inbound() {
        inbound.drain();
    }

    @Scheduled(fixedDelayString = "${usi.teams-personal.worker.tick:2s}")
    void images() {
        while (images.processNext()) { }
    }
}
