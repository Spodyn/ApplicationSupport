package com.unifiedsupportinbox.routing.internal;

import com.unifiedsupportinbox.routing.NewCaseRouting;
import com.unifiedsupportinbox.workflow.CaseRuleAssignment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * DEC-ROUTING-RULES-001: evaluates enabled rules in order when intake creates a Case. A rule matches when any of its
 * conditions match (a rule without conditions matches every new Case). The first matching rule whose target is
 * available assigns the Case; round-robin rotates over its people and skips anyone who is away or inactive. A rule only
 * sets the owner through the workflow ASSIGN semantics; when no rule applies the Case stays NEW.
 */
@Service
class AssignmentRuleRouter implements NewCaseRouting {

    private final AssignmentRuleRepository rules;
    private final CaseRuleAssignment assignment;
    private final JdbcTemplate jdbc;

    AssignmentRuleRouter(AssignmentRuleRepository rules, CaseRuleAssignment assignment, JdbcTemplate jdbc) {
        this.rules = rules;
        this.assignment = assignment;
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID route(NewCase newCase) {
        Objects.requireNonNull(newCase, "newCase");
        for (AssignmentRule rule : rules.enabled()) {
            if (!matches(rule, newCase)) continue;
            UUID owner = rule.targetType() == AssignmentRule.TargetType.ROUND_ROBIN
                    ? roundRobin(rule, newCase)
                    : single(rule, newCase);
            if (owner != null) return owner;
        }
        return null;
    }

    @Override
    @Transactional
    public UUID routeClassified(UUID caseId, String topic, String correlationId) {
        if (topic == null || topic.isBlank()) return null;
        List<NewCase> pending = jdbc.query("""
                SELECT c.id, c.channel_id, c.customer_id,
                       (SELECT m.words FROM messages m WHERE m.case_id = c.id AND m.inbound AND m.kind = 'CUSTOMER'
                        ORDER BY m.created_at, m.id LIMIT 1) AS first_body
                FROM cases c WHERE c.id = ? AND c.status = 'NEW' AND c.owner_user_id IS NULL
                FOR UPDATE OF c
                """, (rs, row) -> new NewCase(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), topic, correlationId), caseId);
        if (pending.isEmpty()) return null;
        // Only a topic condition can have changed since intake, so only rules with one are worth evaluating again.
        NewCase newCase = pending.getFirst();
        for (AssignmentRule rule : rules.enabled()) {
            if (rule.topics().isEmpty() || !matches(rule, newCase)) continue;
            UUID owner = rule.targetType() == AssignmentRule.TargetType.ROUND_ROBIN
                    ? roundRobin(rule, newCase)
                    : single(rule, newCase);
            if (owner != null) return owner;
        }
        return null;
    }

    static boolean matches(AssignmentRule rule, NewCase newCase) {
        if (rule.channelIds().isEmpty() && rule.customerIds().isEmpty() && rule.phrases().isEmpty() && rule.topics().isEmpty()) return true;
        if (newCase.topic() != null && rule.topics().stream().anyMatch(topic -> topic.equalsIgnoreCase(newCase.topic()))) return true;
        if (newCase.channelId() != null && rule.channelIds().contains(newCase.channelId())) return true;
        if (newCase.customerId() != null && rule.customerIds().contains(newCase.customerId())) return true;
        String text = newCase.firstMessageText() == null ? "" : newCase.firstMessageText().toLowerCase(Locale.ROOT);
        return rule.phrases().stream().anyMatch(phrase -> text.contains(phrase.toLowerCase(Locale.ROOT)));
    }

    private UUID single(AssignmentRule rule, NewCase newCase) {
        UUID target = rule.targetUserIds().getFirst();
        if (!available(List.of(target)).contains(target)) return null;
        return assignment.assign(newCase.caseId(), target, rule.id(), newCase.correlationId()) ? target : null;
    }

    private UUID roundRobin(AssignmentRule rule, NewCase newCase) {
        // Serialize concurrent intake on the rule so the rotation cursor never hands two Cases the same turn.
        UUID last = rules.lockCursor(rule.id());
        List<UUID> order = rotation(rule.targetUserIds(), last);
        Set<UUID> available = available(order);
        for (UUID candidate : order) {
            if (!available.contains(candidate)) continue;
            if (assignment.assign(newCase.caseId(), candidate, rule.id(), newCase.correlationId())) {
                rules.advanceCursor(rule.id(), candidate);
                return candidate;
            }
        }
        return null;
    }

    /** The configured people starting after the last one that received a Case. */
    static List<UUID> rotation(List<UUID> targets, UUID last) {
        int start = last == null ? 0 : targets.indexOf(last) + 1;
        List<UUID> order = new ArrayList<>(targets.size());
        for (int offset = 0; offset < targets.size(); offset++) {
            order.add(targets.get((start + offset) % targets.size()));
        }
        return order;
    }

    private Set<UUID> available(List<UUID> candidates) {
        return Set.copyOf(jdbc.query("""
                SELECT id FROM users
                WHERE id = ANY (?)
                  AND active = TRUE
                  AND role IN ('USER', 'ADMIN')
                  AND (valid_from IS NULL OR valid_from <= CURRENT_TIMESTAMP)
                  AND (valid_until IS NULL OR valid_until > CURRENT_TIMESTAMP)
                  AND (away_until IS NULL OR away_until <= CURRENT_TIMESTAMP)
                """, (rs, row) -> rs.getObject("id", UUID.class), (Object) candidates.toArray(UUID[]::new)));
    }
}
