package com.unifiedsupportinbox.push.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * VAPID identity for Web Push (RFC 8292). The private key is a server secret supplied by the operator
 * (USI_PUSH_VAPID_PRIVATE_KEY); it is never sent to the browser. Push stays off until all three values are set.
 */
@ConfigurationProperties(prefix = "usi.push")
public record PushProperties(
        @DefaultValue("") String vapidPublicKey,
        @DefaultValue("") String vapidPrivateKey,
        @DefaultValue("") String vapidSubject) {

    boolean configured() {
        return !vapidPublicKey.isBlank() && !vapidPrivateKey.isBlank()
                && (vapidSubject.startsWith("mailto:") || vapidSubject.startsWith("https://"));
    }
}
