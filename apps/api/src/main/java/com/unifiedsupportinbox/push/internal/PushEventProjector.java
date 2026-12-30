package com.unifiedsupportinbox.push.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DEC-WEB-PUSH-001: turns Case events into per-person push deliveries. Only people who have a subscribed browser
 * and kept the event type on get one. Text is metadata only (Case number, customer, channel) in the organisation's
 * language; a customer message body never enters a push. Every delivery has a deduplication key, so a redelivered
 * event never notifies twice.
 */
@Service
class PushEventProjector {

    static final Duration TTL = Duration.ofHours(24);
    private static final Duration ASSIGNMENT_RECENCY = Duration.ofMinutes(15);
    private static final String ELIGIBLE = """
            u.active = TRUE AND u.role IN ('USER', 'ADMIN')
              AND (u.valid_from IS NULL OR u.valid_from <= CURRENT_TIMESTAMP)
              AND (u.valid_until IS NULL OR u.valid_until > CURRENT_TIMESTAMP)
              AND EXISTS (SELECT 1 FROM push_subscriptions s WHERE s.user_id = u.id)
            """;

    private final JdbcTemplate jdbc;

    PushEventProjector(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A new unassigned Case notifies everyone who wants new Cases; a rule-assigned one is left to {@link #caseUpdated}. */
    @Transactional
    int caseCreated(UUID caseId) {
        CaseInfo info = info(caseId);
        if (info == null || info.ownerId() != null || !List.of("NEW", "PARTIALLY_IGNORED").contains(info.status())) return 0;
        boolean pl = polish();
        String title = pl ? "Nowa sprawa od " + info.who() + " (" + info.provider() + ")" : "New case from " + info.who() + " (" + info.provider() + ")";
        int created = 0;
        for (UUID user : recipients("new_case", null)) {
            created += enqueue("new-case:" + caseId + ":" + user, user, "NEW_CASE", info, title, info.reference() + " · " + info.channel());
        }
        return created;
    }

    /** Someone else (an administrator or a routing rule) made this person the owner. */
    @Transactional
    int caseUpdated(UUID caseId) {
        CaseInfo info = info(caseId);
        if (info == null || info.ownerId() == null || !"VERIFICATION".equals(info.status())) return 0;
        var assignment = jdbc.query("""
                SELECT id, actor_user_id FROM audit_events
                WHERE case_id = ? AND action IN ('CASE_ASSIGN', 'CASE_REASSIGN') AND metadata_json ->> 'ownerUserId' = ?
                  AND occurred_at > ?
                ORDER BY occurred_at DESC, id DESC LIMIT 1
                """, (rs, row) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)},
                caseId, info.ownerId().toString(), OffsetDateTime.now(ZoneOffset.UTC).minus(ASSIGNMENT_RECENCY));
        if (assignment.isEmpty() || info.ownerId().equals(assignment.getFirst()[1])) return 0;
        if (recipients("assigned", info.ownerId()).isEmpty()) return 0;
        boolean pl = polish();
        return enqueue("assigned:" + assignment.getFirst()[0], info.ownerId(), "ASSIGNED", info,
                pl ? "Przypisano Ci sprawę " + info.reference() : "Case " + info.reference() + " was assigned to you",
                info.who() + " · " + info.provider());
    }

    /** A customer wrote again in a Case someone owns; the first message of a Case is the new-Case push instead.
     * If the owner's account no longer works, everyone else is told, as for response deadlines. */
    @Transactional
    int messageCreated(UUID messageId) {
        var message = jdbc.query("""
                SELECT m.case_id, m.inbound AND m.kind = 'CUSTOMER' AS customer,
                       EXISTS (SELECT 1 FROM messages f WHERE f.case_id = m.case_id AND f.inbound AND f.kind = 'CUSTOMER'
                               AND (f.created_at, f.id) < (m.created_at, m.id)) AS follow_up
                FROM messages m WHERE m.id = ?
                """, (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getBoolean(2), rs.getBoolean(3)}, messageId);
        if (message.isEmpty() || !(Boolean) message.getFirst()[1] || !(Boolean) message.getFirst()[2]) return 0;
        CaseInfo info = info((UUID) message.getFirst()[0]);
        if (info == null || info.ownerId() == null || List.of("RESOLVED", "IGNORED").contains(info.status())) return 0;
        boolean owned = eligibleOwner(info.ownerId());
        boolean pl = polish();
        int created = 0;
        for (UUID user : recipients("customer_reply", owned ? info.ownerId() : null)) {
            created += enqueue("reply:" + messageId + (owned ? "" : ":" + user), user, "CUSTOMER_REPLY", info,
                    pl ? "Nowa odpowiedź klienta — " + info.reference() : "New customer reply — " + info.reference(),
                    info.who() + " · " + info.provider());
        }
        return created;
    }

    /** Response deadlines that reached their warning time and are still open notify the owner, or everyone if unowned. */
    @Transactional
    int slaWarnings(Instant now) {
        OffsetDateTime at = now.atOffset(ZoneOffset.UTC);
        var warnings = jdbc.query("""
                SELECT d.id, d.case_id, d.due_at FROM case_operational_deadlines d JOIN cases c ON c.id = d.case_id
                WHERE d.ended_at IS NULL AND d.reminded_at IS NULL AND d.warning_at IS NOT NULL
                  AND d.warning_at <= ? AND d.warning_at > ? AND d.due_at > ?
                  AND ((d.kind = 'FOLLOW_UP' AND c.status = 'WAITING_FOR_CUSTOMER')
                      OR (d.kind <> 'FOLLOW_UP' AND c.status IN ('NEW', 'PARTIALLY_IGNORED', 'VERIFICATION')))
                ORDER BY d.warning_at LIMIT 200
                """, (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, OffsetDateTime.class).toInstant()}, at, at.minusHours(1), at);
        boolean pl = polish();
        int created = 0;
        for (Object[] warning : warnings) {
            CaseInfo info = info((UUID) warning[1]);
            if (info == null) continue;
            long minutes = Math.max(1, Duration.between(now, (Instant) warning[2]).toMinutes());
            List<UUID> owner = info.ownerId() == null ? List.of() : recipients("sla_warning", info.ownerId());
            List<UUID> people = info.ownerId() != null && eligibleOwner(info.ownerId()) ? owner : recipients("sla_warning", null);
            for (UUID user : people) {
                created += enqueue("sla:" + warning[0] + ":" + user, user, "SLA_WARNING", info,
                        (pl ? "SLA za " + minutes + " min — " : "SLA due in " + minutes + " min — ") + info.reference(),
                        info.who() + " · " + info.provider());
            }
        }
        return created;
    }

    private boolean eligibleOwner(UUID ownerId) {
        Boolean active = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM users u WHERE u.id = ? AND u.active = TRUE
                  AND (u.valid_until IS NULL OR u.valid_until > CURRENT_TIMESTAMP))
                """, Boolean.class, ownerId);
        return Boolean.TRUE.equals(active);
    }

    /** Subscribed, eligible people with the preference on (no stored preference means on); optionally one person. */
    private List<UUID> recipients(String preference, UUID only) {
        return jdbc.query("""
                SELECT u.id FROM users u LEFT JOIN push_preferences p ON p.user_id = u.id
                WHERE %s AND COALESCE(p.%s, TRUE) AND (?::uuid IS NULL OR u.id = ?::uuid)
                ORDER BY u.id
                """.formatted(ELIGIBLE, preference), (rs, row) -> rs.getObject(1, UUID.class), only, only);
    }

    private int enqueue(String key, UUID user, String kind, CaseInfo info, String title, String body) {
        return jdbc.update("""
                INSERT INTO push_deliveries (deduplication_key, user_id, kind, case_id, title, body, url, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (deduplication_key) DO NOTHING
                """, key, user, kind, info.id(), limit(title, 200), limit(body, 300), "/cases?caseId=" + info.id(),
                OffsetDateTime.now(ZoneOffset.UTC).plus(TTL));
    }

    private boolean polish() {
        return jdbc.query("SELECT interface_language FROM organization_settings LIMIT 1", (rs, row) -> rs.getString(1))
                .stream().findFirst().map(language -> !language.toLowerCase().startsWith("en")).orElse(true);
    }

    private CaseInfo info(UUID caseId) {
        return jdbc.query("""
                SELECT c.id, c.reference, c.status, c.owner_user_id, c.provider, cu.name AS customer, ch.name AS channel
                FROM cases c LEFT JOIN customers cu ON cu.id = c.customer_id LEFT JOIN channels ch ON ch.id = c.channel_id
                WHERE c.id = ?
                """, (rs, row) -> new CaseInfo(rs.getObject("id", UUID.class), rs.getString("reference"), rs.getString("status"),
                rs.getObject("owner_user_id", UUID.class), providerLabel(rs.getString("provider")), rs.getString("customer"),
                rs.getString("channel")), caseId).stream().findFirst().orElse(null);
    }

    static String providerLabel(String provider) {
        if (provider == null) return "";
        return switch (provider) {
            case "SLACK" -> "Slack";
            case "TEAMS" -> "Microsoft Teams";
            case "TELEGRAM" -> "Telegram";
            case "EMAIL" -> "E-mail";
            case "WHATSAPP" -> "WhatsApp";
            case "TEAMS_PERSONAL" -> "Teams Free";
            case "DISCORD" -> "Discord";
            default -> provider;
        };
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }

    record CaseInfo(UUID id, String reference, String status, UUID ownerId, String provider, String customer, String channel) {
        String who() {
            return customer != null ? customer : channel != null ? "#" + channel : reference;
        }

        @Override
        public String channel() {
            return channel == null ? "" : "#" + channel;
        }
    }
}
