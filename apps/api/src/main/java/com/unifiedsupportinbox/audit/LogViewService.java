package com.unifiedsupportinbox.audit;

import com.unifiedsupportinbox.CursorCodec;
import com.unifiedsupportinbox.CursorPosition;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Audit Logs and App Logs of this installation (DEC-LOG-VIEWS-001). */
@Service
class LogViewService {
    private static final int DEFAULT_LIMIT = 50;

    private final LogViewRepository entries;
    private final CursorCodec cursors;

    LogViewService(LogViewRepository entries, CursorCodec cursors) {
        this.entries = entries;
        this.cursors = cursors;
    }

    @Transactional(readOnly = true)
    Page search(Filters filters, String cursor, Integer requestedLimit) {
        int limit = requestedLimit == null ? DEFAULT_LIMIT : requestedLimit;
        String scope = scope(filters);
        CursorPosition position = cursor == null ? null : cursors.decode(cursor, scope);
        List<Entry> found = entries.find(filters, position == null ? null : position.sortValue(),
                position == null ? null : position.id(), limit + 1);
        if (found.size() <= limit) return new Page(found, null);
        List<Entry> page = found.subList(0, limit);
        return new Page(page, cursors.encode(new CursorPosition(page.getLast().occurredAt(), page.getLast().id()), scope));
    }

    @Transactional(readOnly = true)
    Options options(Kind kind, boolean owner) {
        return new Options(entries.actions(kind, owner), entries.people(kind, owner));
    }

    private static String scope(Filters filters) {
        try {
            return "log-view:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(filters.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
    }

    enum Kind { AUDIT, APP }

    record Filters(Kind kind, boolean owner, Instant from, Instant to, String person, String action, boolean errorsOnly, String search) {
    }

    record Entry(UUID id, Instant occurredAt, AuditActorType actorType, String actorEmail, String actorName, String action,
            String entityType, String subject, UUID caseId, String caseReference, boolean failed, String errorCode,
            Integer httpStatus, String correlationId, String metadataJson) {
    }

    record Page(List<Entry> items, String nextCursor) {
    }

    record Options(List<String> actions, List<String> people) {
    }
}
