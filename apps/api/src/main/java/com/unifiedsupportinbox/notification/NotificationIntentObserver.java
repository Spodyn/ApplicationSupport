package com.unifiedsupportinbox.notification;

import com.unifiedsupportinbox.notification.NotificationDeliveryQueue.NotificationIntent;

/**
 * Additional, provider-neutral consumer of every validated notification intent. Observers run in
 * the producer's transaction after chat routes are fanned out, so they must only write durable
 * rows (for example an outbox or delivery queue) and must never call a remote provider.
 */
public interface NotificationIntentObserver {

    void observe(NotificationIntent intent);
}
