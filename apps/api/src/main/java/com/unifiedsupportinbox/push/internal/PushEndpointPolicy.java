package com.unifiedsupportinbox.push.internal;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * The server only ever POSTs to the browser vendors' push services. A subscription endpoint is browser-supplied,
 * so any other host is refused to keep the push worker from being used to reach arbitrary URLs.
 */
final class PushEndpointPolicy {

    private static final List<String> ALLOWED_SUFFIXES = List.of(
            "fcm.googleapis.com", "push.services.mozilla.com", "push.apple.com", "notify.windows.com");

    private PushEndpointPolicy() {
    }

    static boolean allowed(String endpoint) {
        if (endpoint == null || endpoint.length() > 2048) return false;
        try {
            URI uri = URI.create(endpoint);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null) return false;
            if (uri.getPort() != -1 && uri.getPort() != 443) return false;
            String normalized = host.toLowerCase(Locale.ROOT);
            return ALLOWED_SUFFIXES.stream().anyMatch(suffix -> normalized.equals(suffix) || normalized.endsWith("." + suffix));
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }
}
