package com.unifiedsupportinbox.routing;

import java.util.UUID;

/** Called by intake, in its transaction, after a new Case and its first customer Message are stored. */
public interface NewCaseRouting {

    /** Applies the first matching enabled routing rule; returns the assigned owner, or null when none applied. */
    UUID route(NewCase newCase);

    record NewCase(UUID caseId, UUID channelId, UUID customerId, String firstMessageText, String correlationId) {
    }
}
