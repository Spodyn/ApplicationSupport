package com.unifiedsupportinbox.messaging;

import java.util.List;
import java.util.UUID;

/** Current reactions to stored messages. They never change a Case, its deadlines or what is unread. */
public interface MessageReactions {

    record Reaction(String authorRef, String authorName, String emoji, boolean own) {}

    /** Whether the stored reactions differ; true also while the message itself is not stored yet. */
    boolean differs(UUID integrationId, String conversationId, String externalMessageId, List<Reaction> reactions);

    /** Replaces all reactions to one message with the provider's current state. */
    void replace(UUID integrationId, String conversationId, String externalMessageId, List<Reaction> reactions, String correlationId);
}
