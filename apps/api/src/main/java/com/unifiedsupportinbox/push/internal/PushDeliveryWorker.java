package com.unifiedsupportinbox.push.internal;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.interfaces.ECPrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * DEC-WEB-PUSH-001: claims due push deliveries with SKIP LOCKED and sends them to every browser of the person,
 * outside any database transaction. A gone subscription (404/410) is removed; rate limits and server errors retry
 * with backoff until the delivery expires. The endpoint URL is never logged.
 */
@Component
class PushDeliveryWorker {

    static final int MAX_ATTEMPTS = 6;
    private static final Logger LOGGER = LoggerFactory.getLogger(PushDeliveryWorker.class);
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final int BATCH = 50;

    private final JdbcTemplate jdbc;
    private final PushTransport transport;
    private final PushProperties properties;
    private final PushEventProjector projector;
    private final ObjectMapper json;
    private final boolean scheduled;

    PushDeliveryWorker(JdbcTemplate jdbc, PushTransport transport, PushProperties properties, PushEventProjector projector,
            ObjectMapper json, @Value("${usi.push.worker.enabled:true}") boolean scheduled) {
        this.jdbc = jdbc;
        this.transport = transport;
        this.properties = properties;
        this.projector = projector;
        this.json = json;
        this.scheduled = scheduled;
    }

    @Scheduled(fixedDelayString = "${usi.push.worker.poll-interval:10s}", initialDelayString = "${usi.push.worker.poll-interval:10s}")
    void poll() {
        if (!scheduled || !properties.configured()) return;
        try {
            projector.slaWarnings(Instant.now());
            runOnce();
        } catch (RuntimeException exception) {
            LOGGER.warn("Push delivery poll failed; reason={}", exception.getClass().getSimpleName());
        }
    }

    /** Sends one batch; returns how many deliveries reached at least one browser. */
    int runOnce() {
        jdbc.update("""
                UPDATE push_deliveries SET status = 'EXPIRED', lease_until = NULL, updated_at = now()
                WHERE status IN ('PENDING', 'SENDING') AND expires_at <= now()
                """);
        if (!properties.configured()) return 0;
        ECPrivateKey key;
        try {
            key = WebPushCrypto.privateKey(WebPushCrypto.decode(properties.vapidPrivateKey()));
        } catch (GeneralSecurityException | IllegalArgumentException invalid) {
            LOGGER.warn("Push VAPID private key is invalid; no push is sent");
            return 0;
        }
        List<Claim> claims = jdbc.query("""
                UPDATE push_deliveries d
                SET status = 'SENDING', attempts = d.attempts + 1, lease_until = now() + (? * interval '1 millisecond'), updated_at = now()
                WHERE d.id IN (
                    SELECT id FROM push_deliveries
                    WHERE expires_at > now() AND ((status = 'PENDING' AND next_attempt_at <= now())
                        OR (status = 'SENDING' AND lease_until < now()))
                    ORDER BY next_attempt_at, id LIMIT ?
                    FOR UPDATE SKIP LOCKED)
                RETURNING d.id, d.user_id, d.kind, d.case_id, d.title, d.body, d.url, d.attempts
                """, (rs, row) -> new Claim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8)), LEASE.toMillis(), BATCH);
        int sent = 0;
        for (Claim claim : claims) if (deliver(claim, key)) sent++;
        return sent;
    }

    private boolean deliver(Claim claim, ECPrivateKey key) {
        List<Subscription> subscriptions = jdbc.query("SELECT id, endpoint, p256dh, auth FROM push_subscriptions WHERE user_id = ?",
                (rs, row) -> new Subscription(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)), claim.userId());
        if (subscriptions.isEmpty()) {
            finish(claim, "FAILED", "NO_SUBSCRIPTION");
            return false;
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("title", claim.title());
        message.put("body", claim.body());
        message.put("url", claim.url());
        message.put("tag", claim.caseId() == null ? claim.kind() : claim.kind() + ":" + claim.caseId());
        byte[] payload = json.writeValueAsString(message).getBytes(StandardCharsets.UTF_8);
        boolean delivered = false;
        boolean retry = false;
        for (Subscription subscription : subscriptions) {
            Outcome outcome = send(subscription, payload, key, claim.kind());
            switch (outcome) {
                case SENT -> {
                    delivered = true;
                    jdbc.update("UPDATE push_subscriptions SET last_success_at = now(), failure_count = 0 WHERE id = ?", subscription.id());
                }
                case GONE -> jdbc.update("DELETE FROM push_subscriptions WHERE id = ?", subscription.id());
                case RETRY -> retry = true;
                case REJECTED -> jdbc.update("UPDATE push_subscriptions SET failure_count = failure_count + 1 WHERE id = ?", subscription.id());
            }
        }
        if (delivered) {
            finish(claim, "SENT", null);
        } else if (retry && claim.attempts() < MAX_ATTEMPTS) {
            long delayMs = Math.min(Duration.ofMinutes(30).toMillis(), Duration.ofSeconds(30).toMillis() << Math.min(claim.attempts() - 1, 6));
            jdbc.update("""
                    UPDATE push_deliveries SET status = 'PENDING', lease_until = NULL, last_error_code = 'PUSH_SERVICE_RETRY',
                        next_attempt_at = now() + (? * interval '1 millisecond'), updated_at = now()
                    WHERE id = ? AND status = 'SENDING'
                    """, delayMs, claim.id());
        } else {
            finish(claim, "FAILED", retry ? "ATTEMPTS_EXHAUSTED" : "PUSH_REJECTED");
        }
        return delivered;
    }

    private Outcome send(Subscription subscription, byte[] payload, ECPrivateKey key, String kind) {
        if (!PushEndpointPolicy.allowed(subscription.endpoint())) return Outcome.GONE;
        try {
            URI endpoint = URI.create(subscription.endpoint());
            byte[] body = WebPushCrypto.encrypt(payload, WebPushCrypto.decode(subscription.p256dh()), WebPushCrypto.decode(subscription.auth()));
            Map<String, String> headers = Map.of(
                    "Authorization", WebPushCrypto.vapidAuthorization(endpoint, properties.vapidSubject(), key, properties.vapidPublicKey(), Instant.now()),
                    "Content-Encoding", "aes128gcm",
                    "Content-Type", "application/octet-stream",
                    "TTL", String.valueOf(PushEventProjector.TTL.toSeconds()),
                    "Urgency", "SLA_WARNING".equals(kind) ? "high" : "normal");
            int status = transport.send(endpoint, headers, body);
            if (status >= 200 && status < 300) return Outcome.SENT;
            if (status == 404 || status == 410) return Outcome.GONE;
            if (status == 429 || status >= 500) return Outcome.RETRY;
            LOGGER.info("Push service rejected a message; status={}", status);
            return Outcome.REJECTED;
        } catch (GeneralSecurityException | IllegalArgumentException invalid) {
            return Outcome.GONE;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Outcome.RETRY;
        } catch (java.io.IOException network) {
            return Outcome.RETRY;
        }
    }

    private void finish(Claim claim, String status, String errorCode) {
        jdbc.update("""
                UPDATE push_deliveries SET status = ?, lease_until = NULL, last_error_code = ?,
                    sent_at = CASE WHEN ? = 'SENT' THEN now() END, updated_at = now()
                WHERE id = ? AND status = 'SENDING'
                """, status, errorCode, status, claim.id());
    }

    private enum Outcome { SENT, GONE, RETRY, REJECTED }

    private record Claim(UUID id, UUID userId, String kind, UUID caseId, String title, String body, String url, int attempts) {}

    private record Subscription(UUID id, String endpoint, String p256dh, String auth) {}
}
