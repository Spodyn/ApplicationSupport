package com.unifiedsupportinbox.routing.internal;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class AssignmentRuleRepository {

    private static final String COLUMNS = """
            id, position, name, enabled, channel_ids, customer_ids, phrases, topics, target_type, target_user_ids,
            last_assigned_user_id, updated_at, version
            """;

    private final JdbcTemplate jdbc;

    AssignmentRuleRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<AssignmentRule> enabled() {
        return jdbc.query("SELECT " + COLUMNS + " FROM assignment_rules WHERE enabled ORDER BY position, id", this::map);
    }

    List<AssignmentRule> all() {
        return jdbc.query("SELECT " + COLUMNS + " FROM assignment_rules ORDER BY position, id", this::map);
    }

    Optional<AssignmentRule> find(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM assignment_rules WHERE id = ?", this::map, id).stream().findFirst();
    }

    /** Locks the rule row and returns the last person it assigned (null when none yet or the rule is gone). */
    UUID lockCursor(UUID id) {
        List<UUID> last = new java.util.ArrayList<>(1);
        jdbc.query("SELECT last_assigned_user_id FROM assignment_rules WHERE id = ? FOR UPDATE",
                rs -> { last.add(rs.getObject(1, UUID.class)); }, id);
        return last.isEmpty() ? null : last.getFirst();
    }

    void advanceCursor(UUID id, UUID userId) {
        jdbc.update("UPDATE assignment_rules SET last_assigned_user_id = ? WHERE id = ?", userId, id);
    }

    AssignmentRule insert(Input input) {
        return jdbc.queryForObject("""
                INSERT INTO assignment_rules (position, name, enabled, channel_ids, customer_ids, phrases, topics, target_type, target_user_ids)
                VALUES ((SELECT COALESCE(max(position) + 1, 0) FROM assignment_rules), ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING
                """ + COLUMNS, this::map, input.name(), input.enabled(), uuids(input.channelIds()),
                uuids(input.customerIds()), input.phrases().toArray(String[]::new), input.topics().toArray(String[]::new),
                input.targetType().name(), uuids(input.targetUserIds()));
    }

    Optional<AssignmentRule> update(UUID id, long version, Input input) {
        return jdbc.query("""
                UPDATE assignment_rules
                SET name = ?, enabled = ?, channel_ids = ?, customer_ids = ?, phrases = ?, topics = ?, target_type = ?,
                    target_user_ids = ?,
                    last_assigned_user_id = CASE WHEN last_assigned_user_id = ANY (?) THEN last_assigned_user_id END,
                    updated_at = now(), version = version + 1
                WHERE id = ? AND version = ?
                RETURNING
                """ + COLUMNS, this::map, input.name(), input.enabled(), uuids(input.channelIds()),
                uuids(input.customerIds()), input.phrases().toArray(String[]::new), input.topics().toArray(String[]::new),
                input.targetType().name(), uuids(input.targetUserIds()), uuids(input.targetUserIds()), id, version).stream().findFirst();
    }

    boolean delete(UUID id) {
        return jdbc.update("DELETE FROM assignment_rules WHERE id = ?", id) == 1;
    }

    /** Rewrites positions 0..n-1 in the given order; the caller holds the row locks from {@link #ids()}. */
    void reorder(List<UUID> ids) {
        for (int position = 0; position < ids.size(); position++) {
            jdbc.update("UPDATE assignment_rules SET position = ?, updated_at = now(), version = version + 1 WHERE id = ?",
                    position, ids.get(position));
        }
    }

    /** Every rule id, locked for a reorder. */
    List<UUID> ids() {
        return jdbc.query("SELECT id FROM assignment_rules ORDER BY id FOR UPDATE", (rs, row) -> rs.getObject(1, UUID.class));
    }

    int count(String table, List<UUID> ids, String extraCondition) {
        if (ids.isEmpty()) return 0;
        Integer count = jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE id = ANY (?) " + extraCondition,
                Integer.class, (Object) uuids(ids));
        return count == null ? 0 : count;
    }

    private static UUID[] uuids(List<UUID> values) {
        return values.toArray(UUID[]::new);
    }

    private AssignmentRule map(ResultSet rs, int row) throws SQLException {
        return new AssignmentRule(
                rs.getObject("id", UUID.class),
                rs.getInt("position"),
                rs.getString("name"),
                rs.getBoolean("enabled"),
                uuidList(rs.getArray("channel_ids")),
                uuidList(rs.getArray("customer_ids")),
                textList(rs.getArray("phrases")),
                textList(rs.getArray("topics")),
                AssignmentRule.TargetType.valueOf(rs.getString("target_type")),
                uuidList(rs.getArray("target_user_ids")),
                rs.getObject("last_assigned_user_id", UUID.class),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant(),
                rs.getLong("version"));
    }

    private static List<UUID> uuidList(Array array) throws SQLException {
        if (array == null) return List.of();
        return Arrays.stream((Object[]) array.getArray()).map(value -> (UUID) value).toList();
    }

    private static List<String> textList(Array array) throws SQLException {
        if (array == null) return List.of();
        return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }

    record Input(String name, boolean enabled, List<UUID> channelIds, List<UUID> customerIds, List<String> phrases, List<String> topics,
            AssignmentRule.TargetType targetType, List<UUID> targetUserIds) {
    }
}
