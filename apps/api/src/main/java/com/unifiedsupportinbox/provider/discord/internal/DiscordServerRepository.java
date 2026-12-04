package com.unifiedsupportinbox.provider.discord.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** DEC-DISCORD-CHANNEL-001: one Integration is one Discord server (guild) with the application's bot. */
@Repository
class DiscordServerRepository {

    private final JdbcClient jdbc;

    DiscordServerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record DiscordServer(UUID integrationId, String applicationId, String guildId, UUID defaultCustomerId,
            String displayName, String guildName, String status, String secretRef, Instant gatewayConnectedAt,
            String lastErrorCode) {}

    Optional<DiscordServer> find(UUID integrationId) {
        return select("WHERE d.integration_id = :id").param("id", integrationId).query(this::map).optional();
    }

    List<DiscordServer> enabled() {
        return select("WHERE i.status = 'ENABLED'").query(this::map).list();
    }

    boolean guildTaken(String guildId, UUID except) {
        return jdbc.sql("SELECT count(*) FROM discord_servers WHERE guild_id = :guild AND (CAST(:except AS uuid) IS NULL OR integration_id <> :except)")
                .param("guild", guildId).param("except", except).query(Long.class).single() > 0;
    }

    void insert(UUID integrationId, String applicationId, String guildId, UUID defaultCustomerId) {
        jdbc.sql("""
                INSERT INTO discord_servers (integration_id, application_id, guild_id, default_customer_id)
                VALUES (:id, :application, :guild, :customer)
                """).param("id", integrationId).param("application", applicationId).param("guild", guildId)
                .param("customer", defaultCustomerId).update();
    }

    void update(UUID integrationId, String applicationId, UUID defaultCustomerId) {
        jdbc.sql("""
                UPDATE discord_servers SET application_id = :application, default_customer_id = :customer,
                       last_error_code = NULL, updated_at = now()
                WHERE integration_id = :id
                """).param("id", integrationId).param("application", applicationId).param("customer", defaultCustomerId).update();
    }

    /** Takes or renews the gateway lease; only one application instance holds a server's gateway connection. */
    boolean lease(UUID integrationId, UUID owner, Duration duration) {
        return jdbc.sql("""
                UPDATE discord_servers SET gateway_owner = :owner, gateway_lease_until = now() + make_interval(secs => :seconds)
                WHERE integration_id = :id
                  AND (gateway_owner IS NULL OR gateway_owner = :owner OR gateway_lease_until IS NULL OR gateway_lease_until < now())
                """).param("id", integrationId).param("owner", owner).param("seconds", (double) duration.toSeconds()).update() == 1;
    }

    void release(UUID integrationId, UUID owner) {
        jdbc.sql("""
                UPDATE discord_servers SET gateway_owner = NULL, gateway_lease_until = NULL, gateway_connected_at = NULL
                WHERE integration_id = :id AND gateway_owner = :owner
                """).param("id", integrationId).param("owner", owner).update();
    }

    void connected(UUID integrationId, UUID owner) {
        jdbc.sql("""
                UPDATE discord_servers SET gateway_connected_at = now(), last_error_code = NULL
                WHERE integration_id = :id AND gateway_owner = :owner
                """).param("id", integrationId).param("owner", owner).update();
    }

    void failed(UUID integrationId, String errorCode) {
        jdbc.sql("UPDATE discord_servers SET last_error_code = :code, gateway_connected_at = NULL WHERE integration_id = :id")
                .param("id", integrationId).param("code", errorCode).update();
    }

    void recordThread(UUID integrationId, String threadId, String parentChannelId) {
        jdbc.sql("""
                INSERT INTO discord_threads (integration_id, thread_id, parent_channel_id) VALUES (:id, :thread, :parent)
                ON CONFLICT (integration_id, thread_id) DO NOTHING
                """).param("id", integrationId).param("thread", threadId).param("parent", parentChannelId).update();
    }

    Optional<String> threadParent(UUID integrationId, String threadId) {
        return jdbc.sql("SELECT parent_channel_id FROM discord_threads WHERE integration_id = :id AND thread_id = :thread")
                .param("id", integrationId).param("thread", threadId).query(String.class).optional();
    }

    /**
     * The conversation (thread key) a known message of this server belongs to: a stored Case message (customer or
     * agent), or a customer message that was accepted but not yet processed, so a quick reply still groups correctly.
     */
    Optional<String> threadKeyOfMessage(UUID integrationId, String messageId) {
        return jdbc.sql("""
                SELECT key FROM (
                    SELECT COALESCE(m.external_thread_key, c.external_thread_key) AS key, 1 AS rank
                    FROM messages m JOIN cases c ON c.id = m.case_id
                    WHERE c.integration_id = :id AND m.external_message_id = :message
                    UNION ALL
                    SELECT e.payload_json->>'threadKey', 2
                    FROM inbound_events e
                    WHERE e.integration_id = :id AND e.provider = 'DISCORD' AND e.external_event_id = :message
                ) known WHERE key IS NOT NULL ORDER BY rank LIMIT 1
                """).param("id", integrationId).param("message", messageId).query(String.class).optional();
    }

    private JdbcClient.StatementSpec select(String where) {
        return jdbc.sql("""
                SELECT d.integration_id, d.application_id, d.guild_id, d.default_customer_id, d.gateway_connected_at,
                       d.last_error_code, i.display_name, i.workspace_name, i.status, i.secret_ref
                FROM discord_servers d JOIN integrations i ON i.id = d.integration_id
                """ + where);
    }

    private DiscordServer map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        OffsetDateTime connected = rs.getObject("gateway_connected_at", OffsetDateTime.class);
        return new DiscordServer(rs.getObject("integration_id", UUID.class), rs.getString("application_id"),
                rs.getString("guild_id"), rs.getObject("default_customer_id", UUID.class), rs.getString("display_name"),
                rs.getString("workspace_name"), rs.getString("status"), rs.getString("secret_ref"), connected == null ? null : connected.toInstant(),
                rs.getString("last_error_code"));
    }
}
