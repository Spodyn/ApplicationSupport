package com.unifiedsupportinbox.provider.slack.internal;

import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Command;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Binds the provider identity of a SUPPORT_ACCOUNT reply when its echo arrives before the send result.
 * Only the {@code client_msg_id} or the file id USI sent identifies the reply; the shared author never does.
 */
@Component
class SlackSendEcho {

    private static final Pattern MESSAGE_ID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final JdbcTemplate jdbc;

    SlackSendEcho(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * True when the message carries a file USI uploaded: its id is stored before Slack shares the file, so a file of
     * the shared account is never taken for a customer message.
     */
    boolean ownFile(JsonNode event) {
        for (JsonNode message : List.of(event, event.path("message"), event.path("previous_message"))) {
            for (SlackFileReference file : SlackFileReference.from(message)) {
                if (Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT EXISTS (SELECT 1 FROM slack_outbound_uploads WHERE slack_file_id = ?)",
                        Boolean.class, file.id()))) return true;
            }
        }
        return false;
    }

    void bind(Command command, String clientMessageId) {
        if (!MESSAGE_ID.matcher(clientMessageId).matches()) return;
        jdbc.update("""
                UPDATE messages m SET external_message_id = ?
                FROM cases c
                WHERE c.id = m.case_id AND m.id = ? AND m.external_message_id IS NULL
                  AND m.kind = 'SUPPORT' AND m.sender_mode = 'SUPPORT_ACCOUNT'
                  AND c.integration_id = ? AND c.channel_id = ?
                  AND COALESCE(m.external_thread_key, c.external_thread_key) = ?
                """, command.externalMessageId(), UUID.fromString(clientMessageId),
                command.integrationId(), command.channelId(), command.externalThreadKey());
    }
}
