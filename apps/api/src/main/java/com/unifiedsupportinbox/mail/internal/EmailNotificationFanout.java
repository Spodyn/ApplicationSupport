package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.internal.MailRuleRepository.Recipient;
import com.unifiedsupportinbox.mail.internal.MailRuleRepository.Rule;
import com.unifiedsupportinbox.notification.NotificationDeliveryQueue.NotificationIntent;
import com.unifiedsupportinbox.notification.NotificationIntentObserver;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Fans validated notification intents out to e-mail rules in the producer's transaction. Only
 * metadata is queued (Case reference, customer name, event, severity); one e-mail per recipient
 * per intent, whichever rules match.
 */
@Component
class EmailNotificationFanout implements NotificationIntentObserver {

    private static final Duration TTL = Duration.ofHours(24);

    private final MailSettingsRepository settings;
    private final MailRuleRepository rules;
    private final MailDeliveryRepository deliveries;
    private final MailCredentialCipher cipher;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    EmailNotificationFanout(MailSettingsRepository settings, MailRuleRepository rules, MailDeliveryRepository deliveries,
            MailCredentialCipher cipher, JdbcTemplate jdbc, ObjectMapper json) {
        this.settings = settings;
        this.rules = rules;
        this.deliveries = deliveries;
        this.cipher = cipher;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void observe(NotificationIntent intent) {
        if (!settings.enabled()) return;
        List<Rule> matching = rules.listEnabled().stream().filter(rule -> matches(rule, intent)).toList();
        if (matching.isEmpty()) return;
        UUID caseId = caseId(intent.payloadJson());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventType", intent.eventType());
        payload.put("severity", intent.severity());
        if (caseId != null) {
            jdbc.query("""
                    SELECT c.reference, cu.name, u.display_name,
                           CASE WHEN s.first_response_completed_at IS NULL AND s.first_response_stopped_at IS NULL THEN s.first_response_due_at END
                    FROM cases c JOIN customers cu ON cu.id = c.customer_id
                    LEFT JOIN users u ON u.id = c.owner_user_id
                    LEFT JOIN case_sla s ON s.case_id = c.id
                    WHERE c.id = ?
                    """, rs -> {
                payload.put("caseId", caseId.toString());
                payload.put("reference", rs.getString(1));
                payload.put("customer", rs.getString(2));
                payload.put("owner", rs.getString(3));
                var replyDue = rs.getTimestamp(4);
                if (replyDue != null) payload.put("replyDue", replyDue.toInstant().toString());
            }, caseId);
        }
        byte[] ciphertext = cipher.encrypt(MailCredentialCipher.PAYLOAD, json.writeValueAsBytes(payload));
        String locale = settings.organization().locale().code();
        Instant expiresAt = Instant.now().plus(TTL);
        for (Rule rule : matching) {
            for (String recipient : resolve(rule.recipients(), caseId)) {
                deliveries.insertIfAbsent("notification:" + intent.intentKey() + "|" + recipient, "NOTIFICATION",
                        MailTemplates.NOTIFICATION, recipient, locale, rule.id(), null, ciphertext, expiresAt);
            }
        }
    }

    private List<String> resolve(List<Recipient> recipients, UUID caseId) {
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        for (Recipient recipient : recipients) {
            switch (recipient.type()) {
                case "ADDRESS" -> result.add(recipient.value());
                case "ADMINS" -> result.addAll(jdbc.queryForList("""
                        SELECT lower(email) FROM users
                        WHERE role IN ('ADMIN', 'SUPERADMIN') AND active AND NOT (role = 'SUPERADMIN' AND password_hash IS NULL) AND (valid_until IS NULL OR valid_until > now())
                        ORDER BY email
                        """, String.class));
                case "CASE_OWNER" -> {
                    if (caseId != null) result.addAll(jdbc.queryForList("""
                            SELECT lower(u.email) FROM cases c JOIN users u ON u.id = c.owner_user_id
                            WHERE c.id = ? AND u.active AND (u.valid_until IS NULL OR u.valid_until > now())
                            """, String.class, caseId));
                }
                default -> { }
            }
        }
        return result.stream().filter(MailAddresses::valid).toList();
    }

    private UUID caseId(String payloadJson) {
        try {
            JsonNode node = json.readTree(payloadJson).get("caseId");
            return node == null || !node.isString() ? null : UUID.fromString(node.asString());
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static boolean matches(Rule rule, NotificationIntent intent) {
        if (!rule.eventTypes().contains(intent.eventType())) return false;
        return rule.severityFilters().isEmpty()
                || (intent.severity() != null && rule.severityFilters().contains(intent.severity()));
    }
}
