package com.unifiedsupportinbox.channel.internal;

import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.channel.ChannelIngestionPolicy.Decision;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ChannelRepository {

    private static final String SELECT_COLUMNS = """
            SELECT c.id,
                   c.integration_id,
                   i.provider,
                   c.external_channel_id,
                   c.name,
                   c.customer_id,
                   customer.name AS customer_name,
                   c.ignored,
                   c.grouping_strategy,
                   c.active,
                   GREATEST(c.last_message_at, (
                       SELECT max(latest.at) FROM cases k CROSS JOIN LATERAL (
                           SELECT COALESCE(m.provider_created_at, m.created_at) AS at FROM messages m
                           WHERE m.case_id = k.id AND m.kind IN ('CUSTOMER', 'SUPPORT')
                           ORDER BY m.created_at DESC, m.id DESC LIMIT 1) latest
                       WHERE k.channel_id = c.id)) AS last_message_at,
                   c.metadata_json::text AS metadata_json,
                   CASE WHEN i.provider = 'TELEGRAM' THEN c.metadata_json ->> 'telegramChatType' END AS telegram_chat_type
            FROM channels c
            JOIN integrations i ON i.id = c.integration_id
            LEFT JOIN customers customer ON customer.id = c.customer_id
            """;

    private static final RowMapper<ChannelRecord> ROW_MAPPER = ChannelRepository::map;

    private final JdbcTemplate jdbc;

    ChannelRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<ChannelRecord> findAll() {
        return jdbc.query(
                SELECT_COLUMNS + " ORDER BY i.provider, c.name, c.id",
                ROW_MAPPER);
    }

    Optional<ChannelRecord> findById(UUID id) {
        Objects.requireNonNull(id, "id");
        return jdbc.query(SELECT_COLUMNS + " WHERE c.id = ?", ROW_MAPPER, id).stream().findFirst();
    }

    Optional<ChannelRecord> findByIntegrationAndExternalChannel(UUID integrationId, String externalChannelId) {
        Objects.requireNonNull(integrationId, "integrationId");
        String normalizedExternalChannelId = requiredText(externalChannelId, "externalChannelId", 255);
        return jdbc.query(
                        SELECT_COLUMNS + " WHERE c.integration_id = ? AND c.external_channel_id = ?",
                        ROW_MAPPER,
                        integrationId,
                        normalizedExternalChannelId)
                .stream()
                .findFirst();
    }

    Optional<Decision> lockTelegramRoute(UUID integrationId, String externalChannelId) {
        return jdbc.query("""
                SELECT c.id, c.ignored, c.active AND i.status = 'ENABLED' AS active,
                       EXISTS (SELECT 1 FROM customers WHERE id = c.customer_id AND active) AS mapped,
                       GREATEST(c.monitoring_since, i.telegram_enabled_since) AS monitoring_since
                FROM channels c JOIN integrations i ON c.integration_id = i.id
                WHERE i.id = ? AND i.provider = 'TELEGRAM' AND c.external_channel_id = ?
                FOR SHARE OF c, i
                """, (row, index) -> new Decision(row.getObject("id", UUID.class),
                        row.getBoolean("ignored"), row.getBoolean("active"), row.getBoolean("mapped"),
                        nullableInstant(row, "monitoring_since")), integrationId, externalChannelId)
                .stream().findFirst();
    }

    List<ChannelRecord> lockTelegramChannels(UUID integrationId, List<UUID> channelIds) {
        return new NamedParameterJdbcTemplate(jdbc).query(SELECT_COLUMNS + """
                WHERE i.id = :integration AND i.provider = 'TELEGRAM' AND c.id IN (:channels)
                ORDER BY c.id FOR NO KEY UPDATE OF c
                """, Map.of("integration", integrationId, "channels", channelIds), ROW_MAPPER);
    }

    /** The trigger stamps "now" when monitoring starts; the second update moves it back to the first message. */
    void startMonitoring(UUID channelId, java.time.Instant since) {
        jdbc.update("UPDATE channels SET ignored = FALSE WHERE id = ?", channelId);
        jdbc.update("UPDATE channels SET monitoring_since = ? WHERE id = ?", OffsetDateTime.ofInstant(since, ZoneOffset.UTC), channelId);
    }

    int setIgnored(List<UUID> channelIds, boolean ignored) {
        return new NamedParameterJdbcTemplate(jdbc).update("""
                UPDATE channels SET ignored = :ignored
                WHERE id IN (:channels) AND ignored IS DISTINCT FROM :ignored
                """, Map.of("channels", channelIds, "ignored", ignored));
    }

    ChannelRecord upsertDiscovery(DiscoveredChannel discovered) {
        Objects.requireNonNull(discovered, "discovered");
        Objects.requireNonNull(discovered.integrationId(), "integrationId");
        Objects.requireNonNull(discovered.groupingStrategy(), "groupingStrategy");
        String externalChannelId = requiredText(discovered.externalChannelId(), "externalChannelId", 255);
        String name = requiredText(discovered.name(), "name", 255);
        String metadataJson = discovered.metadataJson() == null
                ? "{}"
                : requiredText(discovered.metadataJson(), "metadataJson", Integer.MAX_VALUE);
        var previous = findByIntegrationAndExternalChannel(discovered.integrationId(), externalChannelId);

        ChannelRecord persisted = jdbc.query("""
                INSERT INTO channels (
                    integration_id,
                    external_channel_id,
                    name,
                    customer_id,
                    ignored,
                    grouping_strategy,
                    active,
                    last_message_at,
                    metadata_json
                )
                VALUES (?, ?, ?, ?, ? IN ('TELEGRAM_TOPIC', 'TELEGRAM_CHAT_ACTIVE_CASE', 'DISCORD_ROOT_THREAD', 'TEAMS_PERSONAL_CHAT'), ?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT (integration_id, external_channel_id)
                DO UPDATE SET
                    name = EXCLUDED.name,
                    active = EXCLUDED.active,
                    last_message_at = CASE
                        WHEN channels.last_message_at IS NULL THEN EXCLUDED.last_message_at
                        WHEN EXCLUDED.last_message_at IS NULL THEN channels.last_message_at
                        ELSE GREATEST(channels.last_message_at, EXCLUDED.last_message_at)
                    END,
                    metadata_json = channels.metadata_json || EXCLUDED.metadata_json
                RETURNING id
                """, preparedStatement -> {
            preparedStatement.setObject(1, discovered.integrationId());
            preparedStatement.setString(2, externalChannelId);
            preparedStatement.setString(3, name);
            preparedStatement.setObject(4, discovered.defaultCustomerId());
            preparedStatement.setString(5, discovered.groupingStrategy().name());
            preparedStatement.setString(6, discovered.groupingStrategy().name());
            preparedStatement.setBoolean(7, discovered.active());
            preparedStatement.setObject(
                    8,
                    discovered.lastMessageAt() == null
                            ? null
                            : OffsetDateTime.ofInstant(discovered.lastMessageAt(), ZoneOffset.UTC));
            preparedStatement.setString(9, metadataJson);
        }, (resultSet, rowNumber) -> resultSet.getObject("id", UUID.class)).stream()
                .findFirst()
                .flatMap(this::findById)
                .orElseThrow(() -> new IllegalStateException("Channel discovery upsert did not return a persisted channel."));
        if (previous.isPresent() && !previous.get().name().equals(persisted.name())) {
            // Discovery and the minimal refresh hints commit together. Refetch joins
            // the current Channel name while provider and Case identities stay stable.
            jdbc.update("""
                    INSERT INTO outbox_events(type, aggregate_type, aggregate_id, payload_json, correlation_id)
                    SELECT 'case.updated', 'case', id, jsonb_build_object('caseId', id), ?
                    FROM cases WHERE channel_id = ?
                    """, UUID.randomUUID().toString(), persisted.id());
        }
        return persisted;
    }

    boolean activeCustomerExists(UUID customerId) {
        Objects.requireNonNull(customerId, "customerId");
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM customers WHERE id = ? AND active = TRUE)",
                Boolean.class,
                customerId);
        return Boolean.TRUE.equals(exists);
    }

    ChannelRecord configure(UUID id, UUID customerId, ChannelGroupingStrategy groupingStrategy) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(groupingStrategy, "groupingStrategy");
        return jdbc.query("""
                UPDATE channels
                SET customer_id = ?,
                    grouping_strategy = ?
                WHERE id = ?
                RETURNING id
                """, preparedStatement -> {
            preparedStatement.setObject(1, customerId);
            preparedStatement.setString(2, groupingStrategy.name());
            preparedStatement.setObject(3, id);
        }, (resultSet, rowNumber) -> resultSet.getObject("id", UUID.class)).stream()
                .findFirst()
                .flatMap(this::findById)
                .orElseThrow(() -> new IllegalArgumentException("Channel was not found."));
    }

    ChannelRecord setIgnored(UUID id, boolean ignored) {
        Objects.requireNonNull(id, "id");
        return jdbc.query("""
                UPDATE channels
                SET ignored = ?
                WHERE id = ?
                RETURNING id
                """, preparedStatement -> {
            preparedStatement.setBoolean(1, ignored);
            preparedStatement.setObject(2, id);
        }, (resultSet, rowNumber) -> resultSet.getObject("id", UUID.class)).stream()
                .findFirst()
                .flatMap(this::findById)
                .orElseThrow(() -> new IllegalArgumentException("Channel was not found."));
    }

    ChannelRecord configure(UUID id, UUID customerId, Boolean ignored) {
        Objects.requireNonNull(id, "id");
        return jdbc.query("""
                UPDATE channels
                SET customer_id = ?,
                    ignored = COALESCE(?, ignored)
                WHERE id = ?
                RETURNING id
                """, preparedStatement -> {
            preparedStatement.setObject(1, customerId);
            preparedStatement.setObject(2, ignored, java.sql.Types.BOOLEAN);
            preparedStatement.setObject(3, id);
        }, (resultSet, rowNumber) -> resultSet.getObject("id", UUID.class)).stream()
                .findFirst()
                .flatMap(this::findById)
                .orElseThrow(() -> new IllegalArgumentException("Channel was not found."));
    }

    void markInactive(UUID integrationId, String externalChannelId) {
        jdbc.update("""
                UPDATE channels SET active = FALSE
                WHERE integration_id = ? AND external_channel_id = ? AND active
                """, integrationId, externalChannelId);
    }

    void markMissingInactive(UUID integrationId, java.util.Set<String> externalChannelIds) {
        if (externalChannelIds.isEmpty()) {
            markAllInactive(integrationId);
            return;
        }
        new NamedParameterJdbcTemplate(jdbc).update("""
                UPDATE channels SET active = FALSE
                WHERE integration_id = :integration AND active AND external_channel_id NOT IN (:known)
                """, Map.of("integration", integrationId, "known", externalChannelIds));
    }

    void markAllInactive(UUID integrationId) {
        Objects.requireNonNull(integrationId, "integrationId");
        jdbc.update("UPDATE channels SET active = FALSE WHERE integration_id = ? AND active", integrationId);
    }

    private static ChannelRecord map(ResultSet resultSet, int rowNumber) throws SQLException {
        return new ChannelRecord(
                resultSet.getObject("id", UUID.class),
                resultSet.getObject("integration_id", UUID.class),
                IntegrationProvider.valueOf(resultSet.getString("provider")),
                resultSet.getString("external_channel_id"),
                resultSet.getString("name"),
                resultSet.getObject("customer_id", UUID.class),
                resultSet.getString("customer_name"),
                resultSet.getBoolean("ignored"),
                ChannelGroupingStrategy.valueOf(resultSet.getString("grouping_strategy")),
                resultSet.getBoolean("active"),
                nullableInstant(resultSet, "last_message_at"),
                resultSet.getString("metadata_json"),
                resultSet.getString("telegram_chat_type"));
    }

    private static Instant nullableInstant(ResultSet resultSet, String column) throws SQLException {
        OffsetDateTime value = resultSet.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String requiredText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " exceeds max length " + maxLength);
        }
        return normalized;
    }
}
