package com.unifiedsupportinbox.mail;

import java.time.Instant;
import java.util.UUID;

/**
 * Mail of the owner's console (DEC-PLATFORM-MAIL-001), separate from the mail a company sets up for itself. The caller
 * checks that the person is a superadmin.
 */
public interface PlatformMail {

    /** Whether the owner's mail is switched on. */
    boolean available();

    Settings settings();

    Settings update(UUID actor, SettingsInput input);

    /** Sends one message with the saved settings, also while sending is switched off. */
    TestResult test(UUID actor, String recipient);

    /** What companies without their own server should use; {@code off} when the owner's mail is switched off. */
    String providedVersion();

    /** The owner's server with its password, only for the server agent, which hands it to a company. */
    ProvidedServer provided();

    record ProvidedServer(String version, boolean enabled, String host, Integer port, String security, String username, String password,
            String fromAddress, String fromName, String replyTo) {
        public static final String OFF = "off";

        public static ProvidedServer off() {
            return new ProvidedServer(OFF, false, null, null, null, null, null, null, null, null);
        }

        @Override
        public String toString() {
            return "ProvidedServer[" + version + "]"; // never the password
        }
    }

    record Settings(boolean enabled, String host, int port, String security, String username, boolean passwordConfigured,
            String fromAddress, String fromName, String replyTo, Instant lastTestAt, String lastTestOutcome,
            String lastTestErrorCode, long version, Instant updatedAt) {
    }

    record SettingsInput(Boolean enabled, String host, Integer port, String security, String username, String password,
            Boolean clearPassword, String fromAddress, String fromName, String replyTo, Long version) {
    }

    record TestResult(String outcome, String errorCode, Instant testedAt) {
    }
}
