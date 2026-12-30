package com.unifiedsupportinbox.provider.telegram.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** DEC-PROVIDER-TELEGRAM-001: one Integration is one Telegram bot. */
@Repository
class TelegramBotRepository {

    private final JdbcClient jdbc;

    TelegramBotRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record TelegramBot(UUID integrationId, long botId, String username, boolean readsAllGroupMessages,
            UUID defaultCustomerId, String displayName, String status, String secretRef, Instant connectedAt) {
        boolean enabled() {
            return "ENABLED".equals(status);
        }
    }

    Optional<TelegramBot> find(UUID integrationId) {
        return jdbc.sql("""
                SELECT b.integration_id, b.bot_id, b.username, b.reads_all_group_messages, b.default_customer_id,
                       b.created_at, i.display_name, i.status, i.secret_ref
                FROM telegram_bots b JOIN integrations i ON i.id = b.integration_id WHERE b.integration_id = :id
                """).param("id", integrationId).query((rs, row) -> new TelegramBot(
                rs.getObject("integration_id", UUID.class), rs.getLong("bot_id"), rs.getString("username"),
                rs.getBoolean("reads_all_group_messages"), rs.getObject("default_customer_id", UUID.class),
                rs.getString("display_name"), rs.getString("status"), rs.getString("secret_ref"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant())).optional();
    }

    boolean connected(long botId) {
        return jdbc.sql("SELECT count(*) FROM telegram_bots WHERE bot_id = :bot").param("bot", botId)
                .query(Long.class).single() > 0;
    }

    void insert(UUID integrationId, long botId, String username, boolean readsAll, UUID customer) {
        jdbc.sql("""
                INSERT INTO telegram_bots (integration_id, bot_id, username, reads_all_group_messages, default_customer_id)
                VALUES (:id, :bot, :username, :readsAll, :customer)
                """).param("id", integrationId).param("bot", botId).param("username", username)
                .param("readsAll", readsAll).param("customer", customer).update();
    }

    void update(UUID integrationId, String username, boolean readsAll, UUID customer) {
        jdbc.sql("""
                UPDATE telegram_bots SET username = :username, reads_all_group_messages = :readsAll,
                       default_customer_id = :customer, updated_at = now()
                WHERE integration_id = :id
                """).param("id", integrationId).param("username", username).param("readsAll", readsAll)
                .param("customer", customer).update();
    }

    /** The installation's own shared account writing in a group with the bot is support, not a customer. */
    boolean ownSupportAccount(long userId) {
        return jdbc.sql("SELECT count(*) FROM telegram_account_bindings WHERE account_user_id = :user").param("user", userId)
                .query(Long.class).single() > 0;
    }

    /** The same chat already monitored through another Telegram connection would open every Case twice. */
    boolean monitoredElsewhere(UUID integrationId, String chatId) {
        return jdbc.sql("""
                SELECT count(*) FROM channels c JOIN integrations i ON i.id = c.integration_id
                WHERE i.provider = 'TELEGRAM' AND i.id <> :id AND c.external_channel_id = :chat
                  AND c.active AND NOT c.ignored
                """).param("id", integrationId).param("chat", chatId).query(Long.class).single() > 0;
    }

    /**
     * Keeps one channel and its open Cases when a group gets a new id. The supergroup numbers messages from 1 again, so
     * the old numbers are set aside; otherwise a new message could be taken for one that is already stored.
     */
    void moveChat(UUID integrationId, String from, String to) {
        var ids = java.util.Map.of("id", integrationId, "from", from, "to", to);
        if (jdbc.sql("SELECT id FROM channels WHERE integration_id = :id AND external_channel_id = :from FOR UPDATE")
                .param("id", integrationId).param("from", from).query(UUID.class).optional().isEmpty()) return;
        // The new chat may have been announced first; a channel that already has Cases of its own is left alone.
        jdbc.sql("""
                DELETE FROM channels c WHERE c.integration_id = :id AND c.external_channel_id = :to
                  AND NOT EXISTS (SELECT 1 FROM cases k WHERE k.channel_id = c.id)
                """).param("id", integrationId).param("to", to).update();
        int renamed = jdbc.sql("""
                UPDATE channels SET external_channel_id = :to WHERE integration_id = :id AND external_channel_id = :from
                  AND NOT EXISTS (SELECT 1 FROM channels other WHERE other.integration_id = :id AND other.external_channel_id = :to)
                """).params(ids).update();
        if (renamed == 0) return;
        jdbc.sql("""
                UPDATE messages m SET external_message_id = :from || ':' || m.external_message_id
                FROM cases k WHERE k.id = m.case_id AND k.integration_id = :id AND k.external_conversation_id = :from
                  AND m.external_message_id IS NOT NULL
                """).param("id", integrationId).param("from", from).update();
        jdbc.sql("UPDATE cases SET external_conversation_id = :to WHERE integration_id = :id AND external_conversation_id = :from")
                .params(ids).update();
        // Messages that wait for processing still name the old chat.
        for (String kind : new String[] {"message", "edited_message"}) {
            jdbc.sql("""
                    UPDATE inbound_events SET payload_json = jsonb_set(payload_json::jsonb, ARRAY[:kind, 'chat', 'id'], to_jsonb(CAST(:to AS bigint)))
                    WHERE integration_id = :id AND status <> 'PROCESSED' AND payload_json::jsonb #>> ARRAY[:kind, 'chat', 'id'] = :from
                    """).params(ids).param("kind", kind).update();
        }
    }
}
