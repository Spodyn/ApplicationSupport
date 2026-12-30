package com.unifiedsupportinbox.messaging;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import java.util.List;
import java.util.UUID;

/** People and groups a provider can list for {@code @} mentions, beyond those already seen in the conversation. */
public interface MentionDirectory {

    IntegrationProvider provider();

    /** Best effort and cached; empty when the connection may not read the directory. Never throws. */
    List<Target> targets(UUID integrationId);

    /** @param kind {@code PERSON} or {@code GROUP} */
    record Target(String id, String name, String kind) { }
}
