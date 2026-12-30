package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Provider limits a reply must meet before it is queued, so the agent gets an answer at once instead of a failed
 * delivery. WhatsApp (DEC-WHATSAPP-CHANNEL-001) accepts free-form replies only within 24 hours of the customer's last
 * message and no templates are used; WhatsApp and Discord (DEC-DISCORD-CHANNEL-001) carry text only.
 */
final class ProviderReplyRules {

    /** The end of the WhatsApp reply window for a Case's contact (the Case detail projection uses the same rule). */
    static final String WHATSAPP_WINDOW_SQL = """
            (SELECT max(COALESCE(wm.provider_created_at, wm.created_at)) + interval '24 hours'
             FROM messages wm JOIN cases wc ON wc.id = wm.case_id
             WHERE wc.channel_id = %s AND wm.inbound AND wm.kind = 'CUSTOMER' AND wm.deleted_at IS NULL)
            """;

    private ProviderReplyRules() {
    }

    static void require(JdbcTemplate jdbc, UUID caseId, String body, List<UUID> attachmentIds) {
        Rule rule = jdbc.query("""
                SELECT i.provider,
                       CASE WHEN i.provider = 'WHATSAPP' THEN COALESCE((""" + WHATSAPP_WINDOW_SQL.formatted("c.channel_id") + """
                       ) > statement_timestamp(), FALSE) ELSE TRUE END AS window_open
                FROM cases c JOIN integrations i ON i.id = c.integration_id
                WHERE c.id = ?
                """, (rs, row) -> new Rule(rs.getString("provider"), rs.getBoolean("window_open")), caseId)
                .stream().findFirst().orElse(null);
        if (rule == null) return;
        boolean whatsapp = "WHATSAPP".equals(rule.provider());
        boolean discord = "DISCORD".equals(rule.provider());
        boolean teamsPersonal = "TEAMS_PERSONAL".equals(rule.provider());
        String name = whatsapp ? "WhatsApp" : discord ? "Discord" : "personal Teams";
        if ((whatsapp || discord) && !attachmentIds.isEmpty()) {
            throw ApiProblemException.validationFailed("Attachments cannot be sent to " + name + ".");
        }
        if (whatsapp && !rule.windowOpen()) {
            throw ApiProblemException.conflict(
                    "The WhatsApp reply window is closed. You can reply when the customer writes again.");
        }
        int limit = whatsapp ? 4096 : discord ? 2000 : teamsPersonal ? 20000 : Integer.MAX_VALUE;
        if (body != null && body.length() > limit) {
            throw ApiProblemException.validationFailed("The reply is too long for " + name
                    + " (at most " + limit + " characters).");
        }
    }

    private record Rule(String provider, boolean windowOpen) {}
}
