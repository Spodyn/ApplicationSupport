package com.unifiedsupportinbox.provider.email.internal;

import java.util.Properties;

/**
 * Seam for the TLS trust used by IMAP/SMTP sessions. Production uses the JVM trust store with server identity
 * checks ({@link Default}); only tests replace it to trust their in-process server's certificate.
 */
interface EmailTransportSecurity {

    void customize(String protocol, Properties properties);

    @org.springframework.stereotype.Component
    final class Default implements EmailTransportSecurity {
        @Override
        public void customize(String protocol, Properties properties) {
            // JVM default trust store, TLS 1.2+/identity checks are already set by the caller.
        }
    }
}
