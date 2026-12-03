package com.unifiedsupportinbox.provider.email.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Persistence for IMAP/SMTP support mailboxes; one row per EMAIL integration. */
@Repository
class EmailMailboxRepository {

    enum Security { SSL_TLS, STARTTLS }

    record Mailbox(UUID integrationId, String address, String imapHost, int imapPort, Security imapSecurity,
            String smtpHost, int smtpPort, Security smtpSecurity, String username, byte[] passwordCiphertext,
            String folder, UUID defaultCustomerId, Long uidValidity, long lastUid, Instant monitoringSince,
            Instant lastPollAt, String lastErrorCode, long version, String displayName, String status) {

        @Override
        public String toString() {
            return "Mailbox[" + integrationId + ", " + address + "]";
        }
    }

    record Leased(Mailbox mailbox, UUID lease) {}

    private static final String SELECT = """
            SELECT m.*, i.display_name, i.status
            FROM email_mailboxes m JOIN integrations i ON i.id = m.integration_id
            """;

    private final JdbcTemplate jdbc;

    EmailMailboxRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Mailbox> find(UUID integrationId) {
        return jdbc.query(SELECT + " WHERE m.integration_id = ?", this::map, integrationId).stream().findFirst();
    }

    List<Mailbox> findAll() {
        return jdbc.query(SELECT + " ORDER BY m.address", this::map);
    }

    boolean addressTaken(String address, UUID except) {
        if (except == null) {
            return Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM email_mailboxes WHERE address = ?)", Boolean.class, address));
        }
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM email_mailboxes WHERE address = ? AND integration_id <> ?)",
                Boolean.class, address, except));
    }

    void insert(UUID integrationId, Mailbox values, UUID actor) {
        jdbc.update("""
                INSERT INTO email_mailboxes(integration_id, address, imap_host, imap_port, imap_security, smtp_host,
                    smtp_port, smtp_security, username, password_ciphertext, folder, default_customer_id, updated_by)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, integrationId, values.address(), values.imapHost(), values.imapPort(), values.imapSecurity().name(),
                values.smtpHost(), values.smtpPort(), values.smtpSecurity().name(), values.username(),
                values.passwordCiphertext(), values.folder(), values.defaultCustomerId(), actor);
    }

    /**
     * Optimistic update. Changing the server, account or folder restarts the cursor from the current end of
     * the mailbox, so a reconfiguration never imports old history.
     */
    boolean update(Mailbox values, long expectedVersion, boolean resetCursor, UUID actor) {
        return jdbc.update("""
                UPDATE email_mailboxes SET address = ?, imap_host = ?, imap_port = ?, imap_security = ?, smtp_host = ?,
                    smtp_port = ?, smtp_security = ?, username = ?, password_ciphertext = ?, folder = ?,
                    default_customer_id = ?, version = version + 1, updated_by = ?, updated_at = clock_timestamp(),
                    uid_validity = CASE WHEN ? THEN NULL ELSE uid_validity END,
                    last_uid = CASE WHEN ? THEN 0 ELSE last_uid END,
                    monitoring_since = CASE WHEN ? THEN clock_timestamp() ELSE monitoring_since END,
                    next_poll_at = clock_timestamp(), poll_failures = 0, last_error_code = NULL
                WHERE integration_id = ? AND version = ?
                """, values.address(), values.imapHost(), values.imapPort(), values.imapSecurity().name(),
                values.smtpHost(), values.smtpPort(), values.smtpSecurity().name(), values.username(),
                values.passwordCiphertext(), values.folder(), values.defaultCustomerId(), actor,
                resetCursor, resetCursor, resetCursor, values.integrationId(), expectedVersion) == 1;
    }

    /** Claims one due, enabled mailbox for polling in a single autocommitted statement. */
    Optional<Leased> claimDue(Duration lease) {
        UUID token = UUID.randomUUID();
        List<UUID> claimed = jdbc.query("""
                WITH due AS (
                    SELECT m.integration_id FROM email_mailboxes m JOIN integrations i ON i.id = m.integration_id
                    WHERE i.provider = 'EMAIL' AND i.status = 'ENABLED' AND m.next_poll_at <= clock_timestamp()
                      AND (m.lease_until IS NULL OR m.lease_until <= clock_timestamp())
                    ORDER BY m.next_poll_at, m.integration_id LIMIT 1 FOR UPDATE OF m SKIP LOCKED
                )
                UPDATE email_mailboxes m SET lease_token = ?, lease_until = clock_timestamp() + (? * interval '1 millisecond')
                FROM due WHERE m.integration_id = due.integration_id RETURNING m.integration_id
                """, (rs, row) -> rs.getObject(1, UUID.class), token, lease.toMillis());
        if (claimed.isEmpty()) return Optional.empty();
        return find(claimed.getFirst()).map(mailbox -> new Leased(mailbox, token));
    }

    /** Advances the cursor after the batch's inbound events committed. */
    boolean advance(UUID integrationId, UUID lease, long uidValidity, long lastUid) {
        return jdbc.update("""
                UPDATE email_mailboxes SET uid_validity = ?, last_uid = GREATEST(last_uid, ?)
                WHERE integration_id = ? AND lease_token = ?
                """, uidValidity, lastUid, integrationId, lease) == 1;
    }

    /** Resets the cursor when the server reports a new UIDVALIDITY: the old UIDs no longer identify messages. */
    void resetValidity(UUID integrationId, UUID lease, long uidValidity, long lastUid) {
        jdbc.update("""
                UPDATE email_mailboxes SET uid_validity = ?, last_uid = ?
                WHERE integration_id = ? AND lease_token = ?
                """, uidValidity, lastUid, integrationId, lease);
    }

    void release(UUID integrationId, UUID lease, Duration nextPoll, String errorCode) {
        jdbc.update("""
                UPDATE email_mailboxes SET lease_token = NULL, lease_until = NULL, last_poll_at = clock_timestamp(),
                    last_error_code = CAST(? AS varchar), poll_failures = CASE WHEN CAST(? AS varchar) IS NULL THEN 0 ELSE poll_failures + 1 END,
                    next_poll_at = clock_timestamp() + (? * interval '1 millisecond')
                WHERE integration_id = ? AND lease_token = ?
                """, errorCode, errorCode, nextPoll.toMillis(), integrationId, lease);
    }

    int failures(UUID integrationId) {
        Integer value = jdbc.queryForObject("SELECT poll_failures FROM email_mailboxes WHERE integration_id = ?",
                Integer.class, integrationId);
        return value == null ? 0 : value;
    }

    private Mailbox map(ResultSet rs, int row) throws SQLException {
        long validityValue = rs.getLong("uid_validity");
        Long validity = rs.wasNull() ? null : validityValue;
        return new Mailbox(rs.getObject("integration_id", UUID.class), rs.getString("address"),
                rs.getString("imap_host"), rs.getInt("imap_port"), Security.valueOf(rs.getString("imap_security")),
                rs.getString("smtp_host"), rs.getInt("smtp_port"), Security.valueOf(rs.getString("smtp_security")),
                rs.getString("username"), rs.getBytes("password_ciphertext"), rs.getString("folder"),
                rs.getObject("default_customer_id", UUID.class), validity,
                rs.getLong("last_uid"), instant(rs, "monitoring_since"), instant(rs, "last_poll_at"),
                rs.getString("last_error_code"), rs.getLong("version"), rs.getString("display_name"),
                rs.getString("status"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
