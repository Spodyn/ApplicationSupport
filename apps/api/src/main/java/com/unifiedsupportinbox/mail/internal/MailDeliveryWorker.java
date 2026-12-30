package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.mail.internal.MailDeliveryRepository.Claim;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailSettings;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.Organization;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.Scope;
import com.unifiedsupportinbox.mail.internal.MailTransport.MailTransportException;
import com.unifiedsupportinbox.mail.internal.MailTransport.OutgoingMail;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Durable mail sender: rows are claimed with FOR UPDATE SKIP LOCKED in a single autocommitted
 * statement, the SMTP call runs with no open transaction, and the outcome is written back
 * conditionally. A crashed worker's lease simply expires and another instance retries.
 */
@Component
class MailDeliveryWorker {

    static final int MAX_ATTEMPTS = 8;
    private static final Logger LOGGER = LoggerFactory.getLogger(MailDeliveryWorker.class);
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration BASE_DELAY = Duration.ofSeconds(30);
    private static final Duration MAX_DELAY = Duration.ofMinutes(30);
    private static final int BATCH = 20;
    /** DEC-SHARED-MAIL-001: one company must not use up the mail that every company shares. */
    static final int PROVIDED_DAILY_NOTIFICATIONS = 50;

    private final MailSettingsRepository settings;
    private final MailDeliveryRepository deliveries;
    private final MailCredentialCipher cipher;
    private final MailTransport transport;
    private final ObjectMapper json;
    private final String publicBaseUrl;
    private final boolean scheduled;

    MailDeliveryWorker(MailSettingsRepository settings, MailDeliveryRepository deliveries, MailCredentialCipher cipher,
            MailTransport transport, ObjectMapper json, UsiConfigurationProperties configuration,
            @Value("${usi.mail.worker.enabled:true}") boolean scheduled) {
        this.settings = settings;
        this.deliveries = deliveries;
        this.cipher = cipher;
        this.transport = transport;
        this.json = json;
        this.publicBaseUrl = stripTrailingSlash(configuration.publicBaseUrl().toString());
        this.scheduled = scheduled;
    }

    @Scheduled(fixedDelayString = "${usi.mail.worker.poll-interval:5s}", initialDelayString = "${usi.mail.worker.poll-interval:5s}")
    void poll() {
        if (!scheduled) return;
        try {
            runOnce();
        } catch (RuntimeException exception) {
            LOGGER.warn("Mail delivery poll failed; reason={}", exception.getClass().getSimpleName());
        }
    }

    /** Processes one batch; returns the number of e-mails accepted by the SMTP server. */
    int runOnce() {
        deliveries.expireOverdue();
        // Each side is sent only with its own server; one that is off or broken never holds up the other.
        return runOnce(Scope.PLATFORM) + runOnce(Scope.COMPANY);
    }

    private int runOnce(Scope scope) {
        Scope server = scope == Scope.COMPANY ? settings.companyServer() : scope;
        MailSettings current = settings.load(server);
        if (!current.enabled() || !current.complete()) return 0;
        List<Claim> claims = deliveries.claimDue(scope,
                server != scope && deliveries.notificationsSentToday() >= PROVIDED_DAILY_NOTIFICATIONS, BATCH, LEASE);
        if (claims.isEmpty()) return 0;
        Organization organization = settings.organization();
        char[] password = password(current);
        int sent = 0;
        try {
            for (Claim claim : claims) {
                if (deliver(current, password, organization, claim)) sent++;
            }
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
        return sent;
    }

    private boolean deliver(MailSettings current, char[] password, Organization organization, Claim claim) {
        OutgoingMail mail;
        try {
            mail = render(claim, organization);
        } catch (RuntimeException exception) {
            deliveries.markFailed(claim.id(), "PAYLOAD_INVALID");
            return false;
        }
        try {
            String messageId = transport.send(current, password, mail);
            deliveries.markSent(claim.id(), messageId);
            return true;
        } catch (MailTransportException failure) {
            if (failure.permanent() || claim.attempts() >= MAX_ATTEMPTS) {
                deliveries.markFailed(claim.id(), failure.permanent() ? failure.code() : "ATTEMPTS_EXHAUSTED");
            } else {
                deliveries.markRetry(claim.id(), failure.code(), backoff(claim.attempts()));
            }
            LOGGER.info("Mail delivery attempt failed; deliveryId={}, attempt={}, code={}", claim.id(), claim.attempts(), failure.code());
            return false;
        }
    }

    private OutgoingMail render(Claim claim, Organization organization) {
        byte[] plaintext = cipher.decrypt(MailCredentialCipher.PAYLOAD, claim.payloadCiphertext());
        try {
            JsonNode payload = json.readTree(plaintext);
            return switch (claim.template()) {
                case MailTemplates.ACCOUNT_RESET -> MailTemplates.passwordReset(claim.recipient(), organization.name(),
                        text(payload, "name"), publicBaseUrl + "/activate#reset=" + text(payload, "token"),
                        Instant.parse(text(payload, "expiresAt")));
                case MailTemplates.INVITATION -> MailTemplates.invitation(claim.recipient(), organization.name(),
                        text(payload, "name"), publicBaseUrl + "/activate#invitation=" + text(payload, "token"),
                        Instant.parse(text(payload, "expiresAt")));
                case MailTemplates.COMPANY_DELETION -> MailTemplates.companyDeletion(claim.recipient(), organization.name(),
                        text(payload, "name"), text(payload, "token"), Instant.parse(text(payload, "expiresAt")));
                case MailTemplates.NOTIFICATION -> MailTemplates.notification(claim.recipient(), organization.name(),
                        text(payload, "eventType"), text(payload, "severity"), caseFacts(payload), link(payload));
                case MailTemplates.WEEKLY_REPORT -> MailTemplates.weeklyReport(claim.recipient(), organization.name(),
                        payload, publicBaseUrl);
                default -> throw new IllegalStateException("Unknown mail template.");
            };
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private static MailTemplates.CaseFacts caseFacts(JsonNode payload) {
        String reference = text(payload, "reference");
        if (reference == null) return null;
        String replyDue = text(payload, "replyDue");
        return new MailTemplates.CaseFacts(reference, text(payload, "customer"), text(payload, "owner"),
                replyDue == null ? null : Instant.parse(replyDue));
    }

    private String link(JsonNode payload) {
        String caseId = text(payload, "caseId");
        if (caseId != null) return publicBaseUrl + "/cases?caseId=" + java.util.UUID.fromString(caseId);
        return "integration_disconnected".equals(text(payload, "eventType")) ? publicBaseUrl + "/settings?tab=integrations" : publicBaseUrl;
    }

    private char[] password(MailSettings current) {
        if (!current.passwordConfigured()) return null;
        byte[] raw = cipher.decrypt(MailCredentialCipher.SMTP_LOGIN, current.passwordCiphertext());
        try {
            return new String(raw, java.nio.charset.StandardCharsets.UTF_8).toCharArray();
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static Duration backoff(int attempt) {
        long factor = 1L << Math.min(Math.max(attempt - 1, 0), 10);
        Duration delay = BASE_DELAY.multipliedBy(factor);
        return delay.compareTo(MAX_DELAY) > 0 ? MAX_DELAY : delay;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
