package com.unifiedsupportinbox.mail.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class MailDeliveryRepository {

    private final JdbcTemplate jdbc;

    MailDeliveryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean insertIfAbsent(String deduplicationKey, String category, String template, String recipient, String locale,
            UUID ruleId, UUID userId, byte[] payloadCiphertext, Instant expiresAt) {
        return jdbc.update("""
                INSERT INTO mail_deliveries (deduplication_key, category, template, recipient, locale, rule_id, user_id,
                    payload_ciphertext, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (deduplication_key) DO NOTHING
                """, deduplicationKey, category, template, recipient, locale, ruleId, userId, payloadCiphertext,
                Timestamp.from(expiresAt)) == 1;
    }

    /** A newer one-time link replaces older ones: never deliver a link that can no longer work. */
    void supersedePendingAccountMail(UUID userId, String template) {
        jdbc.update("""
                UPDATE mail_deliveries SET status = 'EXPIRED', payload_ciphertext = NULL, last_error_code = 'SUPERSEDED',
                    lease_until = NULL, updated_at = now()
                WHERE user_id = ? AND template = ? AND category <> 'NOTIFICATION' AND status = 'PENDING'
                """, userId, template);
    }

    int expireOverdue() {
        return jdbc.update("""
                UPDATE mail_deliveries SET status = 'EXPIRED', payload_ciphertext = NULL, last_error_code = 'EXPIRED',
                    lease_until = NULL, updated_at = now()
                WHERE status IN ('PENDING', 'SENDING') AND expires_at <= now()
                  AND (status = 'PENDING' OR lease_until < now())
                """);
    }

    /** Notifications of the last 24 hours that count towards the limit of the provided server. */
    int notificationsSentToday() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM mail_deliveries
                WHERE category = 'NOTIFICATION' AND status = 'SENT' AND sent_at > now() - interval '24 hours'
                """, Integer.class);
    }

    /** With {@code accountMailOnly} notifications keep waiting; sign-in links are never held up. */
    List<Claim> claimDue(MailSettingsRepository.Scope scope, boolean accountMailOnly, int limit, Duration lease) {
        return jdbc.query("""
                UPDATE mail_deliveries d
                SET status = 'SENDING', attempts = d.attempts + 1, lease_until = now() + (? * interval '1 millisecond'),
                    updated_at = now()
                WHERE d.id IN (
                    SELECT id FROM mail_deliveries
                    WHERE expires_at > now() AND (category = 'PLATFORM') = ? AND (category <> 'NOTIFICATION' OR NOT ?)
                      AND ((status = 'PENDING' AND next_attempt_at <= now())
                        OR (status = 'SENDING' AND lease_until < now()))
                    ORDER BY next_attempt_at, id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED)
                RETURNING d.id, d.category, d.template, d.recipient, d.locale, d.payload_ciphertext, d.attempts
                """, (rs, row) -> claim(rs), lease.toMillis(), scope == MailSettingsRepository.Scope.PLATFORM, accountMailOnly, limit);
    }

    boolean markSent(UUID id, String providerMessageId) {
        return jdbc.update("""
                UPDATE mail_deliveries SET status = 'SENT', sent_at = now(), payload_ciphertext = NULL, lease_until = NULL,
                    last_error_code = NULL, provider_message_id = ?, updated_at = now()
                WHERE id = ? AND status = 'SENDING'
                """, providerMessageId == null ? null : truncate(providerMessageId, 255), id) == 1;
    }

    boolean markRetry(UUID id, String errorCode, Duration delay) {
        return jdbc.update("""
                UPDATE mail_deliveries SET status = 'PENDING', lease_until = NULL, last_error_code = ?,
                    next_attempt_at = now() + (? * interval '1 millisecond'), updated_at = now()
                WHERE id = ? AND status = 'SENDING'
                """, errorCode, delay.toMillis(), id) == 1;
    }

    boolean markFailed(UUID id, String errorCode) {
        return jdbc.update("""
                UPDATE mail_deliveries SET status = 'FAILED', payload_ciphertext = NULL, lease_until = NULL,
                    last_error_code = ?, updated_at = now()
                WHERE id = ? AND status = 'SENDING'
                """, errorCode, id) == 1;
    }

    List<DeliveryRow> listRecent(int limit) {
        return jdbc.query("""
                SELECT id, category, template, recipient, status, attempts, last_error_code, created_at, sent_at
                FROM mail_deliveries WHERE category <> 'PLATFORM' ORDER BY created_at DESC, id DESC LIMIT ?
                """, (rs, row) -> new DeliveryRow(
                        rs.getObject("id", UUID.class), rs.getString("category"), rs.getString("template"),
                        rs.getString("recipient"), rs.getString("status"), rs.getInt("attempts"),
                        rs.getString("last_error_code"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("sent_at") == null ? null : rs.getTimestamp("sent_at").toInstant()), limit);
    }

    private static Claim claim(ResultSet rs) throws SQLException {
        return new Claim(rs.getObject("id", UUID.class), rs.getString("category"), rs.getString("template"),
                rs.getString("recipient"), rs.getString("locale"), rs.getBytes("payload_ciphertext"), rs.getInt("attempts"));
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    record Claim(UUID id, String category, String template, String recipient, String locale, byte[] payloadCiphertext, int attempts) {
    }

    record DeliveryRow(UUID id, String category, String template, String recipient, String status, int attempts,
            String lastErrorCode, Instant createdAt, Instant sentAt) {
    }
}
