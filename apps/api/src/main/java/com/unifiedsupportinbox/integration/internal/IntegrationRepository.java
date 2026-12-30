package com.unifiedsupportinbox.integration.internal;

import com.unifiedsupportinbox.integration.IntegrationHealth;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class IntegrationRepository {

    private static final String SELECT_COLUMNS = """
            SELECT id,
                   provider,
                   display_name,
                   status,
                   health,
                   workspace_external_id,
                   workspace_name,
                   secret_ref,
                   config_json::text AS config_json,
                   last_event_at,
                   last_error_code,
                   created_at,
                   updated_at
            FROM integrations
            """;

    private static final RowMapper<IntegrationRecord> ROW_MAPPER = IntegrationRepository::map;

    private final JdbcTemplate jdbc;

    IntegrationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<IntegrationRecord> findAll() {
        return jdbc.query(
                SELECT_COLUMNS + " ORDER BY provider, display_name, id",
                ROW_MAPPER);
    }

    Optional<IntegrationRecord> findById(UUID id) {
        Objects.requireNonNull(id, "id");
        return jdbc.query(SELECT_COLUMNS + " WHERE id = ?", ROW_MAPPER, id)
                .stream()
                .findFirst();
    }

    IntegrationRecord create(
            IntegrationProvider provider,
            String displayName,
            IntegrationStatus status,
            IntegrationHealth health,
            String workspaceExternalId,
            String workspaceName,
            String secretRef,
            String configJson) {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(health, "health");

        String normalizedDisplayName = requiredText(displayName, "displayName", 160);
        String normalizedWorkspaceExternalId = optionalText(workspaceExternalId, "workspaceExternalId", 255);
        String normalizedWorkspaceName = optionalText(workspaceName, "workspaceName", 255);
        String normalizedSecretRef = optionalText(secretRef, "secretRef", 512);
        String normalizedConfigJson = configJson == null ? "{}" : requiredText(configJson, "configJson", Integer.MAX_VALUE);

        return jdbc.query("""
                INSERT INTO integrations (
                    provider,
                    display_name,
                    status,
                    health,
                    workspace_external_id,
                    workspace_name,
                    secret_ref,
                    config_json
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                RETURNING id,
                          provider,
                          display_name,
                          status,
                          health,
                          workspace_external_id,
                          workspace_name,
                          secret_ref,
                          config_json::text AS config_json,
                          last_event_at,
                          last_error_code,
                          created_at,
                          updated_at
                """, preparedStatement -> {
            preparedStatement.setString(1, provider.name());
            preparedStatement.setString(2, normalizedDisplayName);
            preparedStatement.setString(3, status.name());
            preparedStatement.setString(4, health.name());
            preparedStatement.setString(5, normalizedWorkspaceExternalId);
            preparedStatement.setString(6, normalizedWorkspaceName);
            preparedStatement.setString(7, normalizedSecretRef);
            preparedStatement.setString(8, normalizedConfigJson);
        }, ROW_MAPPER).getFirst();
    }

    IntegrationRecord updateStatus(UUID id, IntegrationStatus status) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(status, "status");
        return updateSingle("""
                UPDATE integrations
                SET status = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                RETURNING id,
                          provider,
                          display_name,
                          status,
                          health,
                          workspace_external_id,
                          workspace_name,
                          secret_ref,
                          config_json::text AS config_json,
                          last_event_at,
                          last_error_code,
                          created_at,
                          updated_at
                """, status.name(), id);
    }

    IntegrationRecord updateConfiguration(
            UUID id,
            String displayName,
            String workspaceExternalId,
            String workspaceName,
            String secretRef) {
        Objects.requireNonNull(id, "id");
        String normalizedDisplayName = requiredText(displayName, "displayName", 160);
        String normalizedWorkspaceExternalId = requiredText(workspaceExternalId, "workspaceExternalId", 255);
        String normalizedWorkspaceName = requiredText(workspaceName, "workspaceName", 255);
        String normalizedSecretRef = requiredText(secretRef, "secretRef", 512);

        return jdbc.query("""
                UPDATE integrations
                SET display_name = ?,
                    workspace_external_id = ?,
                    workspace_name = ?,
                    secret_ref = ?,
                    status = 'CONFIGURING',
                    health = 'UNKNOWN',
                    last_error_code = NULL,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                RETURNING id,
                          provider,
                          display_name,
                          status,
                          health,
                          workspace_external_id,
                          workspace_name,
                          secret_ref,
                          config_json::text AS config_json,
                          last_event_at,
                          last_error_code,
                          created_at,
                          updated_at
                """, preparedStatement -> {
            preparedStatement.setString(1, normalizedDisplayName);
            preparedStatement.setString(2, normalizedWorkspaceExternalId);
            preparedStatement.setString(3, normalizedWorkspaceName);
            preparedStatement.setString(4, normalizedSecretRef);
            preparedStatement.setObject(5, id);
        }, ROW_MAPPER).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Integration was not found."));
    }

    IntegrationRecord updateHealth(
            UUID id,
            IntegrationHealth health,
            Instant lastEventAt,
            String lastErrorCode) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(health, "health");
        String normalizedError = optionalText(lastErrorCode, "lastErrorCode", 128);

        return jdbc.query("""
                UPDATE integrations
                SET health = ?,
                    last_event_at = ?,
                    last_error_code = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                RETURNING id,
                          provider,
                          display_name,
                          status,
                          health,
                          workspace_external_id,
                          workspace_name,
                          secret_ref,
                          config_json::text AS config_json,
                          last_event_at,
                          last_error_code,
                          created_at,
                          updated_at
                """, preparedStatement -> {
            preparedStatement.setString(1, health.name());
            preparedStatement.setObject(2, lastEventAt == null ? null : OffsetDateTime.ofInstant(lastEventAt, java.time.ZoneOffset.UTC));
            preparedStatement.setString(3, normalizedError);
            preparedStatement.setObject(4, id);
        }, ROW_MAPPER).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Integration was not found."));
    }

    IntegrationRecord updateHealthPreservingLastEvent(
            UUID id,
            IntegrationHealth health,
            String lastErrorCode) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(health, "health");
        String normalizedError = optionalText(lastErrorCode, "lastErrorCode", 128);

        return jdbc.query("""
                UPDATE integrations
                SET health = ?,
                    last_error_code = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                RETURNING id,
                          provider,
                          display_name,
                          status,
                          health,
                          workspace_external_id,
                          workspace_name,
                          secret_ref,
                          config_json::text AS config_json,
                          last_event_at,
                          last_error_code,
                          created_at,
                          updated_at
                """, preparedStatement -> {
            preparedStatement.setString(1, health.name());
            preparedStatement.setString(2, normalizedError);
            preparedStatement.setObject(3, id);
        }, ROW_MAPPER).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Integration was not found."));
    }

    Optional<SenderModeRecord> findSenderMode(UUID integrationId) {
        return jdbc.query("SELECT mode, version, planned_mode FROM integration_senders WHERE integration_id = ?",
                (resultSet, rowNumber) -> new SenderModeRecord(resultSet.getString("mode"),
                        resultSet.getLong("version"), resultSet.getString("planned_mode")), integrationId)
                .stream().findFirst();
    }

    /** The sender proposed for the next connection of this provider. */
    String defaultSenderMode(IntegrationProvider provider) {
        return jdbc.queryForObject("SELECT COALESCE(planned_mode, mode) FROM integration_sender_modes WHERE provider = ?",
                String.class, provider.name());
    }

    void saveDefaultSenderMode(IntegrationProvider provider, String mode) {
        jdbc.update("""
                UPDATE integration_sender_modes SET mode = ?, planned_mode = NULL, version = version + 1,
                    updated_at = CURRENT_TIMESTAMP WHERE provider = ?
                """, mode, provider.name());
    }

    /** The administrator's choice for an account that is not connected yet; it does not change who sends now. */
    void planSenderMode(UUID integrationId, String mode) {
        jdbc.update("""
                UPDATE integration_senders SET planned_mode = NULLIF(?, mode), updated_at = CURRENT_TIMESTAMP
                WHERE integration_id = ?
                """, mode, integrationId);
    }

    /** Compare-and-swap on the version: false when another change won. */
    boolean updateSenderMode(UUID integrationId, String mode, long expectedVersion) {
        return jdbc.update("""
                UPDATE integration_senders
                SET mode = ?, planned_mode = NULL, version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE integration_id = ? AND version = ?
                """, mode, integrationId, expectedVersion) == 1;
    }

    /**
     * Queued replies are pinned to a sender mode version, not to an account. A newly connected account
     * therefore raises the version while it is the sender, which stops those replies.
     */
    void invalidateQueuedSupportAccountReplies(UUID integrationId) {
        jdbc.update("""
                UPDATE integration_senders
                SET version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE integration_id = ? AND mode = 'SUPPORT_ACCOUNT'
                """, integrationId);
    }

    /** Whether another active Teams connection already receives the team of this one. */
    boolean teamConnectedElsewhere(UUID integrationId) {
        jdbc.query("SELECT pg_advisory_xact_lock(1785219055)", row -> { });
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM teams_instance_binding own
                    JOIN teams_instance_binding other ON other.team_id = own.team_id AND other.integration_id <> own.integration_id
                    JOIN integrations i ON i.id = other.integration_id AND i.status <> 'DISABLED'
                    WHERE own.integration_id = ?)
                """, Boolean.class, integrationId));
    }

    /** Idempotent: returns whether a credential was actually removed. */
    boolean deleteSupportAccountCredential(String secretRef) {
        return jdbc.update("DELETE FROM provider_installed_secrets WHERE secret_ref = ?", secretRef) > 0;
    }

    record SenderModeRecord(String mode, long version, String plannedMode) {
    }

    private IntegrationRecord updateSingle(String sql, String value, UUID id) {
        return jdbc.query(sql, ROW_MAPPER, value, id).stream()
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Integration was not found."));
    }

    private static IntegrationRecord map(ResultSet resultSet, int rowNumber) throws SQLException {
        return new IntegrationRecord(
                resultSet.getObject("id", UUID.class),
                IntegrationProvider.valueOf(resultSet.getString("provider")),
                resultSet.getString("display_name"),
                IntegrationStatus.valueOf(resultSet.getString("status")),
                IntegrationHealth.valueOf(resultSet.getString("health")),
                resultSet.getString("workspace_external_id"),
                resultSet.getString("workspace_name"),
                resultSet.getString("secret_ref"),
                resultSet.getString("config_json"),
                nullableInstant(resultSet, "last_event_at"),
                resultSet.getString("last_error_code"),
                instant(resultSet, "created_at"),
                instant(resultSet, "updated_at"));
    }

    private static Instant instant(ResultSet resultSet, String column) throws SQLException {
        return resultSet.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Instant nullableInstant(ResultSet resultSet, String column) throws SQLException {
        OffsetDateTime value = resultSet.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String requiredText(String value, String field, int maxLength) {
        String normalized = optionalText(value, field, maxLength);
        if (normalized == null) throw new IllegalArgumentException(field + " must not be blank");
        return normalized;
    }

    private static String optionalText(String value, String field, int maxLength) {
        if (value == null) return null;
        String normalized = value.strip();
        if (normalized.isEmpty()) return null;
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " exceeds max length " + maxLength);
        }
        return normalized;
    }
}
