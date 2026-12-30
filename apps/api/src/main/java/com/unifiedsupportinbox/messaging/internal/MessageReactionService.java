package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.cases.CaseStatus;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationOutcome;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.ReactionCommand;
import com.unifiedsupportinbox.messaging.MessageReactions;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Stores provider reactions and lets the Case owner react as the connected account (DEC-TEAMS-PERSONAL-001). */
@Service
class MessageReactionService implements MessageReactions {

    /** The quick reactions offered in the conversation; the server accepts nothing else. */
    static final List<String> OFFERED = List.of("👍", "❤️", "😆", "😮", "😢", "😡");

    private static final String REACTABLE = """
            FROM messages m JOIN cases c ON c.id = m.case_id JOIN integrations i ON i.id = c.integration_id
            WHERE i.provider = 'TEAMS_PERSONAL' AND i.status = 'ENABLED' AND m.kind IN ('CUSTOMER', 'SUPPORT')
              AND m.deleted_at IS NULL AND m.external_message_id IS NOT NULL
              AND (m.inbound OR m.delivery_status IN ('SENT', 'DELIVERED'))
              AND NOT EXISTS (SELECT 1 FROM case_ignore_votes v WHERE v.case_id = c.id AND v.user_id = :viewer)
              AND EXISTS (SELECT 1 FROM users u WHERE u.id = :viewer AND u.active AND u.role IN ('USER', 'ADMIN')
                    AND (u.valid_from IS NULL OR u.valid_from <= CURRENT_TIMESTAMP)
                    AND (u.valid_until IS NULL OR u.valid_until > CURRENT_TIMESTAMP))
              AND c.owner_user_id = :viewer
            """;

    private final JdbcTemplate jdbc;
    private final MessageCreatedOutboxPublisher events;
    private final AuditEventStore audit;
    private final ObjectProvider<MessageDeliveryProvider> providers;
    private final TransactionTemplate tx;

    MessageReactionService(JdbcTemplate jdbc, MessageCreatedOutboxPublisher events, AuditEventStore audit,
            ObjectProvider<MessageDeliveryProvider> providers, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.events = events;
        this.audit = audit;
        this.providers = providers;
        this.tx = new TransactionTemplate(transactions);
    }

    record View(String emoji, int count, boolean own, List<String> authors) {}

    static Map<UUID, List<View>> views(NamedParameterJdbcTemplate jdbc, Collection<UUID> messageIds) {
        if (messageIds.isEmpty()) return Map.of();
        Map<UUID, List<View>> result = new LinkedHashMap<>();
        jdbc.query("""
                SELECT message_id, emoji, count(*) AS total, bool_or(own) AS own,
                       array_agg(COALESCE(author_name, '') ORDER BY created_at, author_ref) AS authors
                FROM message_reactions WHERE message_id IN (:ids)
                GROUP BY message_id, emoji ORDER BY message_id, min(created_at), emoji
                """, Map.of("ids", messageIds), rs -> {
            result.computeIfAbsent(rs.getObject("message_id", UUID.class), ignored -> new ArrayList<>())
                    .add(new View(rs.getString("emoji"), rs.getInt("total"), rs.getBoolean("own"),
                            List.of((String[]) rs.getArray("authors").getArray()).stream().filter(name -> !name.isBlank()).toList()));
        });
        return result;
    }

    /** Messages this person may react to now; the command checks the same rule again. */
    static Set<UUID> reactable(NamedParameterJdbcTemplate jdbc, Collection<UUID> messageIds, UUID viewer) {
        if (messageIds.isEmpty() || viewer == null) return Set.of();
        return new HashSet<>(jdbc.query("SELECT m.id " + REACTABLE + " AND c.status IN (:open) AND m.id IN (:ids)",
                Map.of("viewer", viewer, "ids", messageIds, "open", openStatuses()), (rs, row) -> rs.getObject(1, UUID.class)));
    }

    private static List<String> openStatuses() {
        return java.util.Arrays.stream(CaseStatus.values()).filter(CaseStatus::acceptsOwnerWork).map(Enum::name).toList();
    }

    void react(UUID messageId, UUID actor, String emoji, boolean active) {
        if (emoji == null || !OFFERED.contains(emoji)) throw ApiProblemException.validationFailed("This reaction is not available.");
        var target = jdbc.query("""
                SELECT m.case_id, m.external_message_id, c.integration_id, c.external_conversation_id, i.provider
                FROM messages m JOIN cases c ON c.id = m.case_id JOIN integrations i ON i.id = c.integration_id WHERE m.id = ?
                """, (rs, row) -> new Target(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                rs.getString(4), IntegrationProvider.valueOf(rs.getString(5))), messageId).stream().findFirst()
                .orElseThrow(() -> ApiProblemException.notFound("Message was not found."));
        if (!reactable(new NamedParameterJdbcTemplate(jdbc), List.of(messageId), actor).contains(messageId)) {
            throw ApiProblemException.conflict("Only the owner of an open Case can react, on a channel that supports reactions.");
        }
        var provider = providers.orderedStream().filter(candidate -> candidate.supports(target.provider())).findFirst()
                .orElseThrow(() -> ApiProblemException.conflict("This channel does not support reactions."));
        // Setting the same reaction twice has the same result, so a lost answer may simply be repeated by the person.
        var result = provider.react(new ReactionCommand(target.integrationId(), target.conversationId(), target.externalMessageId(), emoji, active));
        if (result.outcome() != MutationOutcome.CONFIRMED) {
            throw ApiProblemException.conflict("The provider did not confirm the reaction. Try again in a moment.");
        }
        tx.executeWithoutResult(status -> {
            String correlation = UUID.randomUUID().toString();
            // The provider's own report replaces this with the full state.
            if (active) {
                jdbc.update("""
                        INSERT INTO message_reactions(message_id, author_ref, emoji, author_name, own)
                        SELECT ?, ?, ?, NULL, TRUE WHERE NOT EXISTS (
                            SELECT 1 FROM message_reactions WHERE message_id = ? AND emoji = ? AND own)
                        ON CONFLICT DO NOTHING
                        """, messageId, "own", emoji, messageId, emoji);
            } else {
                jdbc.update("DELETE FROM message_reactions WHERE message_id = ? AND emoji = ? AND own", messageId, emoji);
            }
            audit.append(AuditActorType.USER, actor, active ? "MESSAGE_REACTION_ADDED" : "MESSAGE_REACTION_REMOVED", "message",
                    messageId, target.caseId(), Map.of("emoji", emoji));
            events.publishUpdated(messageId, target.caseId(), correlation);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public boolean differs(UUID integrationId, String conversationId, String externalMessageId, List<Reaction> reactions) {
        Stored stored = stored(integrationId, conversationId, externalMessageId, false);
        return stored == null || !current(stored.messageId()).equals(state(reactions));
    }

    @Override
    @Transactional
    public void replace(UUID integrationId, String conversationId, String externalMessageId, List<Reaction> reactions, String correlationId) {
        Stored stored = stored(integrationId, conversationId, externalMessageId, true);
        if (stored == null || current(stored.messageId()).equals(state(reactions))) return;
        Set<String> next = state(reactions);
        jdbc.query("SELECT author_ref, emoji, own FROM message_reactions WHERE message_id = ?",
                (rs, row) -> new Reaction(rs.getString(1), null, rs.getString(2), rs.getBoolean(3)), stored.messageId()).stream()
                .filter(old -> !next.contains(key(old))).forEach(old -> jdbc.update(
                        "DELETE FROM message_reactions WHERE message_id = ? AND author_ref = ? AND emoji = ?",
                        stored.messageId(), old.authorRef(), old.emoji()));
        reactions.forEach(reaction -> jdbc.update("""
                INSERT INTO message_reactions(message_id, author_ref, emoji, author_name, own) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (message_id, author_ref, emoji) DO UPDATE
                    SET author_name = COALESCE(EXCLUDED.author_name, message_reactions.author_name), own = EXCLUDED.own
                """, stored.messageId(), reaction.authorRef(), reaction.emoji(), reaction.authorName(), reaction.own()));
        events.publishUpdated(stored.messageId(), stored.caseId(), correlationId);
    }

    private Stored stored(UUID integrationId, String conversationId, String externalMessageId, boolean lock) {
        return jdbc.query("""
                SELECT m.id, m.case_id FROM messages m JOIN cases c ON c.id = m.case_id
                WHERE c.integration_id = ? AND c.external_conversation_id = ? AND m.external_message_id = ?
                """ + (lock ? " FOR UPDATE OF m" : ""), (rs, row) -> new Stored(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
                integrationId, conversationId, externalMessageId).stream().findFirst().orElse(null);
    }

    private Set<String> current(UUID messageId) {
        return new HashSet<>(jdbc.query("SELECT author_ref, emoji, own FROM message_reactions WHERE message_id = ?",
                (rs, row) -> key(new Reaction(rs.getString(1), null, rs.getString(2), rs.getBoolean(3))), messageId));
    }

    private static Set<String> state(List<Reaction> reactions) {
        return reactions.stream().map(MessageReactionService::key).collect(java.util.stream.Collectors.toSet());
    }

    private static String key(Reaction reaction) {
        return reaction.authorRef() + "|" + reaction.emoji() + "|" + reaction.own();
    }

    private record Stored(UUID messageId, UUID caseId) {}

    private record Target(UUID caseId, String externalMessageId, UUID integrationId, String conversationId, IntegrationProvider provider) {}
}
