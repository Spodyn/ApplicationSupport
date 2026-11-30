package com.unifiedsupportinbox.provider.teams.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;

/** Service reference from authenticated selected-team callbacks, not a channel route. */
@Repository
class TeamsInstallationRouteStore {
    private final JdbcTemplate jdbc;

    TeamsInstallationRouteStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // Called inside authenticated intake after locking the selected team and
    // persisting the source event. There is no provider I/O in this transaction.
    void remember(UUID integration, UUID team, UUID eventId, JsonNode activity) {
        if (!"channel".equals(activity.path("conversation").path("conversationType").asText())) return;
        String service = activity.path("serviceUrl").asText("");
        String bot = activity.path("recipient").path("id").asText("");
        if (!TeamsJwtAuthenticator.safeServiceUrl(service) || bot.isBlank() || bot.length() > 255) return;
        Boolean active = active(activity, bot);
        if (active == null) return;
        Instant occurred;
        try { occurred = Instant.parse(activity.path("timestamp").asText("")); }
        catch (java.time.DateTimeException malformed) { return; }
        jdbc.update("""
                INSERT INTO teams_installation_routes(integration_id,team_id,service_url,bot_id,active,activity_at,source_event_id)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT (integration_id,team_id) DO UPDATE SET
                    service_url=EXCLUDED.service_url,bot_id=EXCLUDED.bot_id,active=EXCLUDED.active,
                    activity_at=EXCLUDED.activity_at,source_event_id=EXCLUDED.source_event_id,updated_at=CURRENT_TIMESTAMP
                WHERE teams_installation_routes.activity_at < EXCLUDED.activity_at
                   OR (teams_installation_routes.activity_at = EXCLUDED.activity_at AND NOT EXCLUDED.active)
                """, integration, team, service, bot, active, OffsetDateTime.ofInstant(occurred, ZoneOffset.UTC), eventId);
    }

    Reference find(UUID integration, UUID team) {
        return jdbc.query("""
                SELECT r.service_url,r.bot_id,r.active FROM teams_installation_routes r
                JOIN teams_instance_binding b ON b.integration_id=r.integration_id AND b.team_id=r.team_id
                JOIN integrations i ON i.id=r.integration_id AND i.provider='TEAMS' AND i.status='ENABLED'
                WHERE r.integration_id=? AND r.team_id=?
                """, (rs, n) -> new Reference(rs.getString(1), rs.getString(2), rs.getBoolean(3)), integration, team)
                .stream().findFirst().orElse(null);
    }

    private static Boolean active(JsonNode activity, String bot) {
        String type = activity.path("type").asText("");
        if (Set.of("message", "messageUpdate", "messageDelete").contains(type)) return true;
        if ("installationUpdate".equals(type)) {
            return switch (activity.path("action").asText("")) {
                case "add", "add-upgrade" -> true;
                case "remove", "remove-upgrade" -> false;
                default -> null;
            };
        }
        if ("conversationUpdate".equals(type)) {
            if (containsBot(activity.path("membersRemoved"), bot)) return false;
            if (containsBot(activity.path("membersAdded"), bot)) return true;
        }
        return null;
    }

    private static boolean containsBot(JsonNode members, String bot) {
        String id = bot.startsWith("28:") ? bot.substring(3) : bot;
        for (JsonNode member : members) {
            if (Set.of(id, "28:" + id).contains(member.path("id").asText(""))) return true;
        }
        return false;
    }

    record Reference(String serviceUrl, String botId, boolean active) { }
}
