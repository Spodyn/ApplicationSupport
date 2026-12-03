package com.unifiedsupportinbox.provider.email.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Message-ID to thread mapping for received and sent e-mail of one mailbox. */
@Repository
class EmailThreadIndex {

    record Thread(String threadKey, String channelAddress, String subject) {}

    private final NamedParameterJdbcTemplate jdbc;

    EmailThreadIndex(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns the thread of the most specific known reference (In-Reply-To first, then References newest first). */
    Optional<Thread> find(UUID integrationId, List<String> references) {
        for (String reference : references) {
            var found = jdbc.query("""
                    SELECT thread_key, sender_address, subject FROM email_thread_index
                    WHERE integration_id = :integration AND message_key = :key
                    """, new MapSqlParameterSource("integration", integrationId).addValue("key", reference),
                    (rs, row) -> new Thread(rs.getString(1), rs.getString(2), rs.getString(3)));
            if (!found.isEmpty()) return Optional.of(found.getFirst());
        }
        return Optional.empty();
    }

    Optional<Thread> byThread(UUID integrationId, String threadKey) {
        return jdbc.query("""
                SELECT thread_key, sender_address, subject FROM email_thread_index
                WHERE integration_id = :integration AND thread_key = :thread AND NOT outbound
                ORDER BY created_at, message_key LIMIT 1
                """, new MapSqlParameterSource("integration", integrationId).addValue("thread", threadKey),
                (rs, row) -> new Thread(rs.getString(1), rs.getString(2), rs.getString(3))).stream().findFirst();
    }

    /** Message keys of the thread, oldest first, for the References header of a reply. */
    List<String> chain(UUID integrationId, String threadKey, int limit) {
        return jdbc.query("""
                SELECT message_key FROM (
                    SELECT message_key, created_at FROM email_thread_index
                    WHERE integration_id = :integration AND thread_key = :thread AND message_key NOT LIKE 'sha256:%'
                    ORDER BY created_at DESC, message_key DESC LIMIT :limit
                ) recent ORDER BY created_at, message_key
                """, new MapSqlParameterSource("integration", integrationId).addValue("thread", threadKey)
                .addValue("limit", limit), (rs, row) -> rs.getString(1));
    }

    void record(UUID integrationId, String messageKey, String threadKey, String channelAddress, String subject,
            boolean outbound) {
        jdbc.update("""
                INSERT INTO email_thread_index(integration_id, message_key, thread_key, sender_address, subject, outbound)
                VALUES (:integration, :key, :thread, :sender, :subject, :outbound)
                ON CONFLICT (integration_id, message_key) DO NOTHING
                """, new MapSqlParameterSource("integration", integrationId).addValue("key", messageKey)
                .addValue("thread", threadKey).addValue("sender", channelAddress)
                .addValue("subject", subject == null ? null : subject.length() > 500 ? subject.substring(0, 500) : subject)
                .addValue("outbound", outbound));
    }
}
