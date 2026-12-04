package com.unifiedsupportinbox.routing;

import java.util.UUID;

/** Called by intake, in its transaction, after a new Case and its first customer Message are stored. */
public interface NewCaseRouting {

    /** Applies the first matching enabled routing rule; returns the assigned owner, or null when none applied. */
    UUID route(NewCase newCase);

    /**
     * DEC-AI-GEMINI-001: called once background classification has given a new Case its AI topic. When the Case is
     * still NEW without an owner, the rules are evaluated again with the topic known; returns the owner or null.
     */
    UUID routeClassified(UUID caseId, String topic, String correlationId);

    /** {@code topic} is null at intake: the AI topic is only known after background classification. */
    record NewCase(UUID caseId, UUID channelId, UUID customerId, String firstMessageText, String topic, String correlationId) {
    }
}
