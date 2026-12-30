package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.integration.TelegramAccountRuntime;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * The single server-side definition of which persisted Messages a provider can reply to. The history
 * projection and the send command share it, so the UI never offers a reply the command would reject.
 */
final class MessageReplyTargets {

    private static final String ELIGIBLE = """
            FROM messages m
            JOIN cases c ON c.id = m.case_id
            JOIN integrations i ON i.id = c.integration_id
            LEFT JOIN channels h ON h.id = c.channel_id
            WHERE m.kind IN ('CUSTOMER', 'SUPPORT') AND m.deleted_at IS NULL
              AND m.external_message_id IS NOT NULL
              AND (m.inbound OR m.delivery_status IN ('SENT', 'DELIVERED'))
              AND CASE i.provider
                    WHEN 'SLACK' THEN COALESCE(m.external_thread_key, c.external_thread_key) ~ '^[0-9]+[.][0-9]+$'
                    WHEN 'TEAMS' THEN m.external_message_id ~ '^[0-9]{1,20}$'
                        AND h.metadata_json->>'teamsContextType' IN ('standardChannel', 'groupChat')
                    WHEN 'TELEGRAM' THEN (split_part(i.workspace_external_id, ':', 1) = :telegramWorkspace
                            OR EXISTS (SELECT 1 FROM telegram_bots b WHERE b.integration_id = i.id))
                        AND m.external_message_id ~ '^[1-9][0-9]{0,15}$'
                    WHEN 'WHATSAPP' THEN m.external_message_id LIKE 'wamid.%'
                    WHEN 'DISCORD' THEN m.external_message_id ~ '^[0-9]{17,20}$'
                    ELSE FALSE
                  END
            """;

    private MessageReplyTargets() {
    }

    static Set<UUID> replyable(NamedParameterJdbcTemplate jdbc, Collection<UUID> messageIds) {
        if (messageIds.isEmpty()) return Set.of();
        return new HashSet<>(jdbc.query("SELECT m.id " + ELIGIBLE + " AND m.id IN (:messageIds)",
                Map.of("telegramWorkspace", TelegramAccountRuntime.WORKSPACE, "messageIds", messageIds),
                (row, index) -> row.getObject(1, UUID.class)));
    }

    static Optional<Target> find(NamedParameterJdbcTemplate jdbc, UUID caseId, UUID messageId) {
        return jdbc.query("""
                SELECT i.provider, m.external_message_id,
                       CASE
                         WHEN i.provider = 'SLACK' THEN COALESCE(m.external_thread_key, c.external_thread_key)
                         WHEN i.provider = 'TEAMS' AND h.metadata_json->>'teamsContextType' = 'standardChannel'
                           THEN COALESCE(m.external_thread_key, c.external_thread_key, m.external_message_id)
                         ELSE c.external_thread_key
                       END AS reply_thread_key
                """ + ELIGIBLE + " AND m.id = :messageId AND m.case_id = :caseId",
                Map.of("telegramWorkspace", TelegramAccountRuntime.WORKSPACE, "messageId", messageId, "caseId", caseId),
                (row, index) -> new Target(row.getString("provider"), row.getString("external_message_id"),
                        row.getString("reply_thread_key"))).stream().findFirst();
    }

    record Target(String provider, String externalMessageId, String threadKey) {
    }
}
