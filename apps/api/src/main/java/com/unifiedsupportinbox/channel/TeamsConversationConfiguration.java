package com.unifiedsupportinbox.channel;

import java.util.UUID;

/** The database owns Teams routing configuration; callers must hold its lock through intake. */
public interface TeamsConversationConfiguration {
    enum Mode { THREAD_BASED, CHANNEL_BASED }
    enum Selection { INHERIT, THREAD_BASED, CHANNEL_BASED }
    Mode lockRouting(UUID integrationId, UUID channelId);
}
