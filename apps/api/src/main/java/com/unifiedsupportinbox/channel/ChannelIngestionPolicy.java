package com.unifiedsupportinbox.channel;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Provider-neutral channel policy used by inbound adapters before creating business effects.
 */
public interface ChannelIngestionPolicy {

    Optional<Decision> resolve(UUID integrationId, String externalChannelId);

    /** Locks the current Telegram route for the caller's inbound transaction. */
    Optional<Decision> lockTelegramRoute(UUID integrationId, String externalChannelId);

    record Decision(UUID channelId, boolean ignored, boolean active, boolean customerMapped, Instant monitoringSince) {
        public Decision(UUID channelId, boolean ignored, boolean active, boolean customerMapped) {
            this(channelId, ignored, active, customerMapped, null);
        }

        public boolean accepts(Instant timestamp) {
            return monitored() && (monitoringSince == null || timestamp.isAfter(monitoringSince));
        }

        public boolean monitored() {
            return active && customerMapped && !ignored;
        }


        public boolean ignoredForInbound() {
            return ignored;
        }
    }
}
