package com.unifiedsupportinbox.provider.teamspersonal.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** DEC-TEAMS-PERSONAL-001: personal Teams accounts and the chats an administrator turned on. */
@Repository
class TeamsPersonalRepository {

    /** A chat is read only while its integration is enabled and the channel is on, active and has an active customer. */
    private static final String APPROVED = """
            FROM channels c
            JOIN integrations i ON i.id = c.integration_id AND i.status = 'ENABLED'
            JOIN customers cu ON cu.id = c.customer_id AND cu.active
            WHERE c.integration_id = :id AND c.active AND NOT c.ignored
            """;

    private final JdbcClient jdbc;

    TeamsPersonalRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Account(UUID integrationId, UUID defaultCustomerId, String displayName, String status, String secretRef,
            String accountRef, String accountName, Instant connectedAt, String lastErrorCode) {}

    record Approval(String chatId, Instant approvedAt, Instant since) {}

    Optional<Account> find(UUID integrationId) {
        return select("WHERE a.integration_id = :id").param("id", integrationId).query(this::map).optional();
    }

    List<Account> enabled() {
        return select("WHERE i.status = 'ENABLED'").query(this::map).list();
    }

    void insert(UUID integrationId, UUID customerId) {
        jdbc.sql("INSERT INTO teams_personal_accounts (integration_id, default_customer_id) VALUES (:id, :customer)")
                .param("id", integrationId).param("customer", customerId).update();
    }

    void updateCustomer(UUID integrationId, UUID customerId) {
        jdbc.sql("UPDATE teams_personal_accounts SET default_customer_id = :customer, updated_at = now() WHERE integration_id = :id")
                .param("id", integrationId).param("customer", customerId).update();
    }

    boolean lease(UUID integrationId, UUID owner, Duration duration) {
        return jdbc.sql("""
                UPDATE teams_personal_accounts SET owner = :owner, lease_until = now() + make_interval(secs => :seconds)
                WHERE integration_id = :id
                  AND (owner IS NULL OR owner = :owner OR lease_until IS NULL OR lease_until < now())
                """).param("id", integrationId).param("owner", owner).param("seconds", (double) duration.toSeconds()).update() == 1;
    }

    void release(UUID integrationId, UUID owner) {
        jdbc.sql("""
                UPDATE teams_personal_accounts SET owner = NULL, lease_until = NULL, connected_at = NULL
                WHERE integration_id = :id AND owner = :owner
                """).param("id", integrationId).param("owner", owner).update();
    }

    /** Binds the integration to the first account that signed in; false when it or the account is bound elsewhere. */
    boolean bind(UUID integrationId, String accountRef, String accountName) {
        return jdbc.sql("""
                UPDATE teams_personal_accounts SET account_ref = :ref, account_name = :name, updated_at = now()
                WHERE integration_id = :id AND (account_ref IS NULL OR account_ref = :ref)
                  AND NOT EXISTS (SELECT 1 FROM teams_personal_accounts o WHERE o.account_ref = :ref AND o.integration_id <> :id)
                """).param("id", integrationId).param("ref", accountRef).param("name", accountName).update() == 1;
    }

    void connected(UUID integrationId) {
        jdbc.sql("UPDATE teams_personal_accounts SET connected_at = now(), last_error_code = NULL WHERE integration_id = :id")
                .param("id", integrationId).update();
    }

    void disconnected(UUID integrationId, String errorCode) {
        jdbc.sql("UPDATE teams_personal_accounts SET connected_at = NULL, last_error_code = :code WHERE integration_id = :id")
                .param("id", integrationId).param("code", errorCode).update();
    }

    boolean approved(UUID integrationId, String chatId) {
        return jdbc.sql("SELECT count(*) " + APPROVED + " AND c.external_channel_id = :chat")
                .param("id", integrationId).param("chat", chatId).query(Long.class).single() > 0;
    }

    /** Aligns approvals with the channels an administrator turned on and returns them with their read-from moment. */
    @Transactional
    List<Approval> approvals(UUID integrationId) {
        jdbc.sql("DELETE FROM teams_personal_approvals WHERE integration_id = :id AND external_chat_id NOT IN (SELECT c.external_channel_id "
                + APPROVED + ")").param("id", integrationId).update();
        jdbc.sql("INSERT INTO teams_personal_approvals (integration_id, external_chat_id) SELECT c.integration_id, c.external_channel_id "
                + APPROVED + " ON CONFLICT DO NOTHING").param("id", integrationId).update();
        Instant last = jdbc.sql("SELECT max(received_at) AS last FROM inbound_events WHERE integration_id = :id")
                .param("id", integrationId).query((rs, row) -> Optional.ofNullable(instant(rs, "last"))).single().orElse(Instant.EPOCH);
        Instant resume = last.minus(Duration.ofMinutes(10));
        return jdbc.sql("SELECT external_chat_id, approved_at FROM teams_personal_approvals WHERE integration_id = :id ORDER BY external_chat_id")
                .param("id", integrationId).query((rs, row) -> {
                    Instant approved = instant(rs, "approved_at");
                    return new Approval(rs.getString("external_chat_id"), approved, resume.isAfter(approved) ? resume : approved);
                }).list();
    }

    Optional<String> chatName(UUID integrationId, String chatId) {
        return jdbc.sql("SELECT name FROM channels WHERE integration_id = :id AND external_channel_id = :chat")
                .param("id", integrationId).param("chat", chatId).query(String.class).optional();
    }

    /** Queues one image of a stored message for download; the same image of the same message is queued once. */
    boolean queueImage(UUID attachmentId, UUID messageId, UUID caseId, String name, String image) {
        if (jdbc.sql("""
                INSERT INTO attachments(id, message_id, case_id, original_filename, content_type, size_bytes, provider_file_id)
                VALUES (:id, :message, :case, :name, 'image/*', 0, :image) ON CONFLICT (id) DO NOTHING
                """).param("id", attachmentId).param("message", messageId).param("case", caseId).param("name", name)
                .param("image", image).update() != 1) return false;
        jdbc.sql("INSERT INTO teams_personal_attachment_jobs(attachment_id, due_at) VALUES (:id, CURRENT_TIMESTAMP)")
                .param("id", attachmentId).update();
        return true;
    }

    /** Whether the message an edit or deletion refers to is stored or still waiting to be processed. */
    boolean messageExpected(UUID integrationId, String chatId, String messageId, String createKey) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM messages m JOIN cases c ON c.id = m.case_id
                               WHERE c.integration_id = :id AND c.external_conversation_id = :chat AND m.external_message_id = :message)
                    OR EXISTS (SELECT 1 FROM inbound_events e WHERE e.integration_id = :id AND e.external_event_id = :key
                               AND e.status IN ('RECEIVED', 'PROCESSING', 'FAILED'))
                """).param("id", integrationId).param("chat", chatId).param("message", messageId).param("key", createKey)
                .query(Boolean.class).single();
    }

    /** The newest name stored for this sender; Teams does not always repeat it after a reconnect. */
    Optional<String> knownAuthor(UUID integrationId, String author) {
        return jdbc.sql("""
                SELECT m.author_name FROM messages m JOIN cases c ON c.id = m.case_id
                WHERE c.integration_id = :id AND m.author_external_id = :author AND m.author_name <> 'Teams user'
                ORDER BY m.created_at DESC LIMIT 1
                """).param("id", integrationId).param("author", author).query(String.class).optional();
    }

    private JdbcClient.StatementSpec select(String where) {
        return jdbc.sql("""
                SELECT a.integration_id, a.default_customer_id, a.account_ref, a.account_name, a.connected_at, a.last_error_code,
                       i.display_name, i.status, i.secret_ref
                FROM teams_personal_accounts a JOIN integrations i ON i.id = a.integration_id
                """ + where);
    }

    private Account map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Account(rs.getObject("integration_id", UUID.class), rs.getObject("default_customer_id", UUID.class),
                rs.getString("display_name"), rs.getString("status"), rs.getString("secret_ref"), rs.getString("account_ref"),
                rs.getString("account_name"), instant(rs, "connected_at"), rs.getString("last_error_code"));
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
