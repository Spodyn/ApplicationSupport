package com.unifiedsupportinbox.customer.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Team note about a customer (DEC-CUSTOMER-HISTORY-001). Like internal Case notes, every authenticated user
 * who works the inbox may read and edit it; edits use an optimistic version and are audited by length only.
 */
@Service
class CustomerNoteService {

    static final int MAX_LENGTH = 2000;

    private final JdbcClient jdbc;
    private final AuditEventStore audit;

    CustomerNoteService(JdbcClient jdbc, AuditEventStore audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    record CustomerNoteView(UUID customerId, String note, Instant updatedAt, String updatedBy, long version) { }

    record CustomerNoteInput(String note, Long version) {
        @Override public String toString() { return "CustomerNoteInput[version=" + version + "]"; }
    }

    @Transactional(readOnly = true)
    CustomerNoteView get(UUID customerId) {
        return jdbc.sql("""
                SELECT c.id, c.team_note, c.team_note_updated_at, u.display_name, c.team_note_version
                FROM customers c LEFT JOIN users u ON u.id = c.team_note_updated_by
                WHERE c.id = :id
                """).param("id", customerId).query((row, index) -> {
                    OffsetDateTime updated = row.getObject("team_note_updated_at", OffsetDateTime.class);
                    return new CustomerNoteView(row.getObject("id", UUID.class), row.getString("team_note"),
                            updated == null ? null : updated.toInstant(), row.getString("display_name"), row.getLong("team_note_version"));
                }).optional().orElseThrow(() -> ApiProblemException.notFound("Customer was not found."));
    }

    @Transactional
    CustomerNoteView update(Authentication actor, UUID customerId, CustomerNoteInput input) {
        UUID user = AuditActors.userId(actor);
        if (user == null) throw ApiProblemException.authenticationRequired();
        String note = input.note() == null ? null : input.note().strip();
        if (note != null && note.isEmpty()) note = null;
        if (note != null && note.length() > MAX_LENGTH) {
            throw ApiProblemException.validationFailed("The customer note is up to " + MAX_LENGTH + " characters.");
        }
        int updated = jdbc.sql("""
                UPDATE customers SET team_note = :note, team_note_updated_at = now(), team_note_updated_by = :user,
                    team_note_version = team_note_version + 1
                WHERE id = :id AND (CAST(:version AS BIGINT) IS NULL OR team_note_version = CAST(:version AS BIGINT))
                """).param("note", note).param("user", user).param("id", customerId).param("version", input.version()).update();
        if (updated == 0) {
            get(customerId);
            throw ApiProblemException.conflict("The customer note was changed by someone else. Reload and try again.");
        }
        audit.append(AuditActors.type(actor), user, "CUSTOMER_NOTE_UPDATED", "customer", customerId, null,
                Map.of("length", note == null ? 0 : note.length()));
        return get(customerId);
    }
}
