package com.unifiedsupportinbox.mail.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
class MailRuleRepository {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() { };
    private static final TypeReference<List<Recipient>> RECIPIENTS = new TypeReference<>() { };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    MailRuleRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    List<Rule> list() {
        return jdbc.query("""
                SELECT id, name, enabled, event_types::text, severity_filters::text, recipients::text, updated_at
                FROM mail_notification_rules ORDER BY name, id
                """, (rs, row) -> map(rs));
    }

    List<Rule> listEnabled() {
        return list().stream().filter(Rule::enabled).toList();
    }

    void lockAll() {
        jdbc.queryForList("SELECT id FROM mail_notification_rules FOR UPDATE", UUID.class);
    }

    void replace(List<Rule> next) {
        List<UUID> keep = new ArrayList<>();
        for (Rule rule : next) {
            if (rule.id() != null) keep.add(rule.id());
        }
        if (keep.isEmpty()) {
            jdbc.update("DELETE FROM mail_notification_rules");
        } else {
            jdbc.update("DELETE FROM mail_notification_rules WHERE NOT (id = ANY (?))",
                    (java.sql.PreparedStatement statement) -> statement.setArray(1,
                            statement.getConnection().createArrayOf("uuid", keep.toArray())));
        }
        for (Rule rule : next) {
            String events = json.writeValueAsString(rule.eventTypes());
            String severities = json.writeValueAsString(rule.severityFilters());
            String recipients = json.writeValueAsString(rule.recipients());
            int updated = rule.id() == null ? 0 : jdbc.update("""
                    UPDATE mail_notification_rules SET name = ?, enabled = ?, event_types = CAST(? AS jsonb),
                        severity_filters = CAST(? AS jsonb), recipients = CAST(? AS jsonb), updated_at = now()
                    WHERE id = ?
                    """, rule.name(), rule.enabled(), events, severities, recipients, rule.id());
            if (updated == 0) {
                jdbc.update("""
                        INSERT INTO mail_notification_rules (name, enabled, event_types, severity_filters, recipients)
                        VALUES (?, ?, CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb))
                        """, rule.name(), rule.enabled(), events, severities, recipients);
            }
        }
    }

    private Rule map(ResultSet rs) throws SQLException {
        return new Rule(rs.getObject("id", UUID.class), rs.getString("name"), rs.getBoolean("enabled"),
                json.readValue(rs.getString(4), STRINGS), json.readValue(rs.getString(5), STRINGS),
                json.readValue(rs.getString(6), RECIPIENTS), rs.getTimestamp("updated_at").toInstant());
    }

    record Rule(UUID id, String name, boolean enabled, List<String> eventTypes, List<String> severityFilters,
            List<Recipient> recipients, Instant updatedAt) {
    }

    record Recipient(String type, String value) {
    }
}
