package com.unifiedsupportinbox.ai.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
class AiSettingsRepository {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() { };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    AiSettingsRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    Settings load() {
        return jdbc.queryForObject("""
                SELECT ai_enabled, translation_enabled, translation_monthly_limit, topics::text, version, updated_at, tag_on_close
                FROM ai_settings WHERE id = 1
                """, (rs, row) -> new Settings(rs.getBoolean(1), rs.getBoolean(2), rs.getInt(3),
                json.readValue(rs.getString(4), STRINGS), rs.getLong(5), rs.getObject(6, OffsetDateTime.class).toInstant(),
                rs.getBoolean(7)));
    }

    Optional<Settings> update(Settings next, long expectedVersion, UUID actor) {
        int updated = jdbc.update("""
                UPDATE ai_settings SET ai_enabled = ?, translation_enabled = ?, translation_monthly_limit = ?, topics = ?::jsonb,
                    tag_on_close = ?,
                    version = version + 1, updated_by = ?, updated_at = now()
                WHERE id = 1 AND version = ?
                """, next.aiEnabled(), next.translationEnabled(), next.translationMonthlyLimit(),
                json.writeValueAsString(next.topics()), next.tagOnClose(), actor, expectedVersion);
        return updated == 1 ? Optional.of(load()) : Optional.empty();
    }

    /** Characters already sent to the translation provider this calendar month (UTC). */
    long translationUsage(Instant now) {
        List<Long> used = jdbc.queryForList("SELECT characters FROM translation_usage WHERE month = ?", Long.class, month(now));
        return used.isEmpty() || used.getFirst() == null ? 0 : used.getFirst();
    }

    /** Atomically adds {@code characters} unless that would pass {@code limit}; false means the hard cap blocks it. */
    boolean reserveTranslation(Instant now, int characters, int limit) {
        if (characters > limit) return false;
        return jdbc.update("""
                INSERT INTO translation_usage (month, characters) VALUES (?, ?)
                ON CONFLICT (month) DO UPDATE SET characters = translation_usage.characters + EXCLUDED.characters
                WHERE translation_usage.characters + EXCLUDED.characters <= ?
                """, month(now), characters, limit) == 1;
    }

    /** Gives back a reservation whose provider call failed. */
    void releaseTranslation(Instant now, int characters) {
        jdbc.update("UPDATE translation_usage SET characters = greatest(0, characters - ?) WHERE month = ?", characters, month(now));
    }

    static LocalDate month(Instant now) {
        return now.atOffset(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1);
    }

    String interfaceLanguage() {
        List<String> languages = jdbc.queryForList("SELECT interface_language FROM organization_settings LIMIT 1", String.class);
        return languages.isEmpty() || !"en".equals(languages.getFirst()) ? "pl" : "en";
    }

    record Settings(boolean aiEnabled, boolean translationEnabled, int translationMonthlyLimit, List<String> topics,
            long version, Instant updatedAt, boolean tagOnClose) {
    }
}
