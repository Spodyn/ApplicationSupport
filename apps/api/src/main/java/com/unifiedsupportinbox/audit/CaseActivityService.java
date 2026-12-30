package com.unifiedsupportinbox.audit;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.CursorCodec;
import com.unifiedsupportinbox.CursorPage;
import com.unifiedsupportinbox.CursorPosition;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Cursor-paged Case timeline backed directly by immutable audit events. */
@Service
class CaseActivityService {
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 100;

    private final CaseActivityRepository events;
    private final CursorCodec cursors;
    private final ObjectMapper json;

    CaseActivityService(CaseActivityRepository events, CursorCodec cursors, ObjectMapper json) {
        this.events = events;
        this.cursors = cursors;
        this.json = json;
    }

    @Transactional(readOnly = true)
    CursorPage<ActivityItem> activity(UUID caseId, UUID viewer, String cursor, Integer requestedLimit) {
        if (!events.caseExists(caseId)) throw ApiProblemException.notFound("Case was not found.");
        int limit = requestedLimit == null ? DEFAULT_LIMIT : requestedLimit;
        if (limit < 1 || limit > MAX_LIMIT) throw new IllegalArgumentException("limit must be between 1 and 100");
        CursorPosition position = cursor == null ? null : cursors.decode(cursor, scope(caseId, viewer));
        List<RawActivity> fetched = events.find(caseId, viewer,
                position == null ? null : position.sortValue(), position == null ? null : position.id(), limit + 1);
        boolean hasMore = fetched.size() > limit;
        List<RawActivity> selected = hasMore ? fetched.subList(0, limit) : fetched;
        List<ActivityItem> items = selected.stream().map(this::view).toList();
        String next = hasMore ? cursors.encode(new CursorPosition(selected.getLast().occurredAt(), selected.getLast().id()), scope(caseId, viewer)) : null;
        return new CursorPage<>(items, next);
    }

    private ActivityItem view(RawActivity event) {
        JsonNode metadata = sanitizedMetadata(event.metadataJson());
        return new ActivityItem(event.id(), event.actorType(), event.actorUserId(), actorLabel(event), event.action(),
                actionDescription(event.action()), workflowChange(metadata),
                event.relatedCaseId() == null ? null : new RelatedCase(event.relatedCaseId(), event.relatedCaseReference()),
                event.occurredAt(), metadata, metadata.path("snoozedAt").asText(null),
                metadata.path("snoozedUntil").asText(null),
                "CASE_REOPEN".equals(event.action()) && ("BREACHED".equals(metadata.path("previousSlaState").asText())
                        || "BREACHED".equals(metadata.path("previousUnclaimedOutcome").asText())));
    }

    private JsonNode sanitizedMetadata(String value) {
        try {
            return AuditMetadata.sanitize(json.readTree(value));
        } catch (JacksonException exception) {
            throw new IllegalStateException("Persisted audit metadata is invalid.", exception);
        }
    }

    private static String actorLabel(RawActivity event) {
        if ("CASE_CUSTOMER_REPLY".equals(event.action())) return "Customer";
        if (event.actorDisplayName() != null) return event.actorDisplayName();
        if (event.actorReference() != null) return event.actorReference();
        return switch (event.actorType()) {
            case SYSTEM -> "System";
            case PROVIDER -> "Provider";
            case USER -> "User";
            case ADMIN -> "Administrator";
        };
    }

    private static String actionDescription(String action) {
        return switch (action) {
            case "SUPPORT_MESSAGE_EDITED" -> "Support message edited";
            case "SUPPORT_MESSAGE_DELETED" -> "Support message deleted";
            case "MESSAGE_MUTATION_REQUESTED" -> "Message mutation requested";
            case "MESSAGE_MUTATION_RETRIED" -> "Message mutation retried";
            case "MESSAGE_MUTATION_RETRY_SCHEDULED" -> "Message mutation retry scheduled";
            case "MESSAGE_MUTATION_FAILED" -> "Message mutation failed";
            case "MESSAGE_MUTATION_UNCERTAIN" -> "Message mutation awaiting confirmation";
            case "CUSTOMER_MESSAGE_EDITED" -> "Customer message edited";
            case "MESSAGE_REACTION_ADDED" -> "Reaction added";
            case "MESSAGE_REACTION_REMOVED" -> "Reaction removed";
            case "CUSTOMER_MESSAGE_DELETED" -> "Customer message deleted";
            case "CASE_CLAIM" -> "Case claimed";
            case "CASE_IGNORE" -> "Case ignore vote recorded";
            case "CASE_REPLY" -> "Support reply sent";
            case "CASE_REPLY_SENDER" -> "Reply sender recorded";
            case "CASE_ASK_CUSTOMER" -> "Customer response requested";
            case "CASE_RESOLVE", "CASE_FORCE_RESOLVE" -> "Case resolved";
            case "CASE_ASSIGN", "CASE_REASSIGN" -> "Case assigned";
            case "CASE_UNASSIGN" -> "Case unassigned";
            case "CASE_SNOOZE" -> "Case snoozed";
            case "CASE_SNOOZE_CANCELLED" -> "Snooze cancelled";
            case "CASE_SNOOZE_DUE" -> "Snooze expired";
            case "CASE_SNOOZE_WOKEN" -> "Snooze ended automatically";
            case "CASE_CUSTOMER_REPLY" -> "Customer replied";
            case "CASE_REPLY_WAITING" -> "Reply delivered, waiting for customer";
            case "CASE_REOPEN" -> "Resolution undone";
            case "CASE_REOPEN_REDIRECTED" -> "Active Case found in the same conversation";
            case "CASE_CONTINUED_FROM" -> "Customer returned after resolution; earlier conversation linked";
            case "CASE_CONTINUED_IN" -> "Customer returned; conversation continues in a new Case";
            case "CASE_WAITING_TIMEOUT" -> "Waiting period expired";
            default -> action.replace('_', ' ').toLowerCase(Locale.ROOT);
        };
    }

    private static WorkflowChange workflowChange(JsonNode metadata) {
        JsonNode previous = metadata.path("previous").path("status");
        JsonNode current = metadata.path("current").path("status");
        if (previous.isTextual() || current.isTextual()) {
            return new WorkflowChange(previous.isTextual() ? previous.asString() : null,
                    current.isTextual() ? current.asString() : null);
        }
        JsonNode legacyCurrent = metadata.path("status");
        return legacyCurrent.isTextual() ? new WorkflowChange(metadata.path("previousStatus").asText(null), legacyCurrent.asString()) : null;
    }

    private static String scope(UUID caseId, UUID viewer) { return "case-activity:" + caseId + ":" + viewer; }

    record RawActivity(UUID id, AuditActorType actorType, UUID actorUserId, String actorReference,
                       String actorDisplayName, String action, Instant occurredAt, String metadataJson,
                       UUID relatedCaseId, String relatedCaseReference) {}
    record ActivityItem(UUID id, AuditActorType actorType, UUID actorUserId, String actorLabel, String action,
                        String actionDescription, WorkflowChange workflowChange, RelatedCase relatedCase,
                        Instant occurredAt, JsonNode metadata, String snoozedAt, String snoozedUntil, boolean historicalSlaBreach) {}
    record WorkflowChange(String previousStatus, String currentStatus) {}
    record RelatedCase(UUID id, String reference) {}
}
