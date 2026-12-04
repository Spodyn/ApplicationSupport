package com.unifiedsupportinbox.push.internal;

import java.net.URI;
import java.util.Map;

/** Sends one encrypted push message; replaced by a fake in tests so CI never contacts a push service. */
interface PushTransport {

    /** Returns the HTTP status of the push service, or throws {@link java.io.IOException} on a network failure. */
    int send(URI endpoint, Map<String, String> headers, byte[] body) throws java.io.IOException, InterruptedException;
}
