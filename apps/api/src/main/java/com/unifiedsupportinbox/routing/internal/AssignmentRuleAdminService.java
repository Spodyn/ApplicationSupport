package com.unifiedsupportinbox.routing.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** DEC-ROUTING-RULES-001: administrator management of routing rules; every change is audited. */
@Service
class AssignmentRuleAdminService {

    static final int MAX_RULES = 100;
    static final int MAX_PHRASE_LENGTH = 100;
    static final int MAX_TOPIC_LENGTH = 60;
    private static final String MANAGE_INTEGRATIONS = "manage_integrations";

    private final AssignmentRuleRepository rules;
    private final AuditEventStore audit;
    private final JdbcTemplate jdbc;

    AssignmentRuleAdminService(AssignmentRuleRepository rules, AuditEventStore audit, JdbcTemplate jdbc) {
        this.rules = rules;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    Catalog catalog(Authentication actor) {
        requireAdmin(actor);
        List<Person> people = jdbc.query("""
                SELECT id, display_name, away_until,
                       active = TRUE
                         AND (valid_from IS NULL OR valid_from <= CURRENT_TIMESTAMP)
                         AND (valid_until IS NULL OR valid_until > CURRENT_TIMESTAMP) AS assignable
                FROM users
                ORDER BY display_name, id
                """, (rs, row) -> {
            OffsetDateTime away = rs.getObject("away_until", OffsetDateTime.class);
            Instant awayUntil = away == null || !away.toInstant().isAfter(Instant.now()) ? null : away.toInstant();
            return new Person(rs.getObject("id", UUID.class), rs.getString("display_name"), rs.getBoolean("assignable"), awayUntil);
        });
        return new Catalog(rules.all().stream().map(AssignmentRuleAdminService::view).toList(), people);
    }

    @Transactional
    RuleView create(Authentication actor, RuleInput input) {
        requireAdmin(actor);
        AssignmentRuleRepository.Input normalized = validate(input);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM assignment_rules", Integer.class);
        if (count != null && count >= MAX_RULES) {
            throw ApiProblemException.validationFailed("At most " + MAX_RULES + " routing rules are allowed.");
        }
        AssignmentRule rule = rules.insert(normalized);
        record(actor, "ASSIGNMENT_RULE_CREATED", null, rule);
        return view(rule);
    }

    @Transactional
    RuleView update(Authentication actor, UUID id, RuleInput input) {
        requireAdmin(actor);
        if (input == null || input.version() == null) throw ApiProblemException.validationFailed("version is required.");
        AssignmentRuleRepository.Input normalized = validate(input);
        AssignmentRule before = rules.find(id).orElseThrow(() -> ApiProblemException.notFound("Routing rule was not found."));
        AssignmentRule rule = rules.update(id, input.version(), normalized)
                .orElseThrow(() -> ApiProblemException.conflict("The routing rule changed; reload and try again."));
        record(actor, "ASSIGNMENT_RULE_UPDATED", before, rule);
        return view(rule);
    }

    @Transactional
    void delete(Authentication actor, UUID id) {
        requireAdmin(actor);
        AssignmentRule rule = rules.find(id).orElseThrow(() -> ApiProblemException.notFound("Routing rule was not found."));
        rules.delete(id);
        record(actor, "ASSIGNMENT_RULE_DELETED", null, rule);
    }

    @Transactional
    Catalog reorder(Authentication actor, List<UUID> order) {
        requireAdmin(actor);
        if (order == null) throw ApiProblemException.validationFailed("ruleIds is required.");
        Set<UUID> existing = new HashSet<>(rules.ids());
        if (order.size() != existing.size() || !existing.equals(new HashSet<>(order))) {
            throw ApiProblemException.conflict("The rule list changed; reload and try again.");
        }
        if (order.isEmpty()) return catalog(actor);
        rules.reorder(order);
        audit.append(AuditActors.type(actor), AuditActors.userId(actor), "ASSIGNMENT_RULES_REORDERED", "ASSIGNMENT_RULE",
                order.getFirst(), null, Map.of("ruleIds", order.stream().map(UUID::toString).toList()));
        return catalog(actor);
    }

    private AssignmentRuleRepository.Input validate(RuleInput input) {
        if (input == null) throw ApiProblemException.validationFailed("A routing rule is required.");
        String name = input.name() == null ? "" : input.name().strip();
        if (name.isEmpty() || name.length() > 120) throw ApiProblemException.validationFailed("name must be 1–120 characters.");
        if (input.targetType() == null) throw ApiProblemException.validationFailed("targetType is required.");
        List<UUID> targets = distinct(input.targetUserIds());
        if (targets.isEmpty()) throw ApiProblemException.validationFailed("At least one person is required.");
        if (input.targetType() == AssignmentRule.TargetType.USER && targets.size() != 1) {
            throw ApiProblemException.validationFailed("A single-person rule needs exactly one person.");
        }
        if (targets.size() > 50) throw ApiProblemException.validationFailed("At most 50 people per rule.");
        List<UUID> channels = distinct(input.channelIds());
        List<UUID> customers = distinct(input.customerIds());
        if (channels.size() > 200 || customers.size() > 200) {
            throw ApiProblemException.validationFailed("At most 200 channels and 200 customers per rule.");
        }
        Set<String> seen = new HashSet<>();
        List<String> phrases = (input.phrases() == null ? List.<String>of() : input.phrases()).stream()
                .map(phrase -> phrase == null ? "" : phrase.strip())
                .filter(phrase -> !phrase.isEmpty())
                .filter(phrase -> seen.add(phrase.toLowerCase(Locale.ROOT)))
                .toList();
        if (phrases.size() > 50 || phrases.stream().anyMatch(phrase -> phrase.length() > MAX_PHRASE_LENGTH)) {
            throw ApiProblemException.validationFailed("At most 50 phrases of up to " + MAX_PHRASE_LENGTH + " characters.");
        }
        Set<String> seenTopics = new HashSet<>();
        List<String> topics = (input.topics() == null ? List.<String>of() : input.topics()).stream()
                .map(topic -> topic == null ? "" : topic.strip())
                .filter(topic -> !topic.isEmpty())
                .filter(topic -> seenTopics.add(topic.toLowerCase(Locale.ROOT)))
                .toList();
        if (topics.size() > 30 || topics.stream().anyMatch(topic -> topic.length() > MAX_TOPIC_LENGTH)) {
            throw ApiProblemException.validationFailed("At most 30 topics of up to " + MAX_TOPIC_LENGTH + " characters.");
        }
        if (rules.count("users", targets, "") != targets.size()) {
            throw ApiProblemException.validationFailed("Every person must be an existing user.");
        }
        if (rules.count("channels", channels, "") != channels.size()) {
            throw ApiProblemException.validationFailed("Every channel must exist.");
        }
        if (rules.count("customers", customers, "") != customers.size()) {
            throw ApiProblemException.validationFailed("Every customer must exist.");
        }
        return new AssignmentRuleRepository.Input(name, input.enabled() == null || input.enabled(), channels, customers,
                phrases, topics, input.targetType(), targets);
    }

    private static List<UUID> distinct(List<UUID> values) {
        if (values == null) return List.of();
        return List.copyOf(new LinkedHashSet<>(values.stream().filter(java.util.Objects::nonNull).toList()));
    }

    private void record(Authentication actor, String action, AssignmentRule before, AssignmentRule rule) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("name", rule.name());
        metadata.put("enabled", rule.enabled());
        metadata.put("targetType", rule.targetType().name());
        metadata.put("targetUserIds", rule.targetUserIds().stream().map(UUID::toString).toList());
        metadata.put("channelCount", rule.channelIds().size());
        metadata.put("customerCount", rule.customerIds().size());
        metadata.put("phraseCount", rule.phrases().size());
        metadata.put("topics", rule.topics());
        if (before == null) audit.append(AuditActors.type(actor), AuditActors.userId(actor), action, "ASSIGNMENT_RULE", rule.id(), null, metadata);
        else audit.appendChange(AuditActors.type(actor), AuditActors.userId(actor), action, "ASSIGNMENT_RULE", rule.id(), before, rule, metadata);
    }

    private static void requireAdmin(Authentication actor) {
        boolean admin = actor != null && actor.isAuthenticated()
                && actor.getAuthorities().stream().anyMatch(authority -> MANAGE_INTEGRATIONS.equals(authority.getAuthority()));
        if (!admin) throw ApiProblemException.accessDenied();
    }

    private static RuleView view(AssignmentRule rule) {
        return new RuleView(rule.id(), rule.position(), rule.name(), rule.enabled(), rule.channelIds(), rule.customerIds(),
                rule.phrases(), rule.topics(), rule.targetType(), rule.targetUserIds(), rule.lastAssignedUserId(), rule.updatedAt(), rule.version());
    }

    record RuleInput(String name, Boolean enabled, List<UUID> channelIds, List<UUID> customerIds, List<String> phrases,
            List<String> topics, AssignmentRule.TargetType targetType, List<UUID> targetUserIds, Long version) {
    }

    record RuleView(UUID id, int position, String name, boolean enabled, List<UUID> channelIds, List<UUID> customerIds,
            List<String> phrases, List<String> topics, AssignmentRule.TargetType targetType, List<UUID> targetUserIds, UUID lastAssignedUserId,
            Instant updatedAt, long version) {
    }

    record Person(UUID id, String displayName, boolean assignable, Instant awayUntil) {
    }

    record Catalog(List<RuleView> rules, List<Person> people) {
    }
}
