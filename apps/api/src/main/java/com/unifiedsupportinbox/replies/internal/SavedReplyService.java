package com.unifiedsupportinbox.replies.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleCatalog;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saved replies (DEC-SAVED-REPLIES-001). Every authenticated user manages their own PERSONAL replies; TEAM
 * replies are readable by everyone and written only by the ADMIN role. Replies are archived, never deleted.
 */
@Service
class SavedReplyService {

    private static final Pattern SHORTCUT = Pattern.compile("[a-z0-9][a-z0-9_-]{0,39}");
    private static final String COLUMNS = """
            id, scope, owner_user_id, name, shortcut, category, language, body, archived, usage_count, last_used_at,
            created_at, updated_at, version""";

    private final JdbcClient jdbc;
    private final AuditEventStore audit;
    private final BusinessHoursScheduleCatalog schedules;

    SavedReplyService(JdbcClient jdbc, AuditEventStore audit, BusinessHoursScheduleCatalog schedules) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.schedules = schedules;
    }

    enum Scope { PERSONAL, TEAM }

    record SavedReplyView(UUID id, Scope scope, boolean mine, String name, String shortcut, String category, String language,
            String body, boolean archived, int usageCount, Instant lastUsedAt, Instant updatedAt, long version, boolean editable) { }

    record BusinessHoursInterval(int dayOfWeek, String start, String end) { }

    record BusinessHours(String timezone, List<BusinessHoursInterval> intervals) { }

    record SavedReplyCatalog(List<SavedReplyView> replies, BusinessHours businessHours) { }

    record SavedReplyInput(Scope scope, String name, String shortcut, String category, String language, String body, Long version) {
        @Override public String toString() { return "SavedReplyInput[" + scope + ", " + name + "]"; }
    }

    @Transactional(readOnly = true)
    SavedReplyCatalog list(Authentication actor, boolean includeArchived) {
        UUID user = requireUser(actor);
        boolean admin = admin(actor);
        List<SavedReplyView> replies = jdbc.sql("SELECT " + COLUMNS + """
                 FROM saved_replies
                 WHERE (scope = 'TEAM' OR owner_user_id = :user) AND (:archived OR NOT archived)
                 ORDER BY lower(coalesce(category, '')), lower(name), id
                """).param("user", user).param("archived", includeArchived)
                .query((row, index) -> view(row, user, admin)).list();
        BusinessHours hours = schedules.findActiveSchedule().map(schedule -> new BusinessHours(schedule.timezone(),
                schedule.intervals().stream().map(i -> new BusinessHoursInterval(i.dayOfWeek(), i.start(), i.end())).toList()))
                .orElse(null);
        return new SavedReplyCatalog(replies, hours);
    }

    @Transactional
    SavedReplyView create(Authentication actor, SavedReplyInput input) {
        UUID user = requireUser(actor);
        Scope scope = input.scope() == null ? Scope.PERSONAL : input.scope();
        if (scope == Scope.TEAM && !admin(actor)) throw ApiProblemException.accessDenied();
        Valid value = validate(input);
        UUID id;
        try {
            id = jdbc.sql("""
                    INSERT INTO saved_replies (scope, owner_user_id, name, shortcut, category, language, body)
                    VALUES (:scope, :owner, :name, :shortcut, :category, :language, :body) RETURNING id
                    """).param("scope", scope.name()).param("owner", scope == Scope.PERSONAL ? user : null)
                    .param("name", value.name()).param("shortcut", value.shortcut()).param("category", value.category())
                    .param("language", value.language()).param("body", value.body()).query(UUID.class).single();
        } catch (DuplicateKeyException duplicate) {
            throw shortcutTaken();
        }
        if (scope == Scope.TEAM) audit(actor, "SAVED_REPLY_CREATED", id, value);
        return find(id, user, admin(actor));
    }

    @Transactional
    SavedReplyView update(Authentication actor, UUID id, SavedReplyInput input) {
        UUID user = requireUser(actor);
        Row current = editable(actor, id, user);
        if (input.scope() != null && input.scope() != current.scope()) {
            throw ApiProblemException.validationFailed("The scope of a saved reply cannot be changed; duplicate it instead.");
        }
        Valid value = validate(input);
        int updated;
        try {
            updated = jdbc.sql("""
                    UPDATE saved_replies SET name = :name, shortcut = :shortcut, category = :category, language = :language,
                        body = :body, updated_at = now(), version = version + 1
                    WHERE id = :id AND (CAST(:version AS BIGINT) IS NULL OR version = CAST(:version AS BIGINT))
                    """).param("name", value.name()).param("shortcut", value.shortcut()).param("category", value.category())
                    .param("language", value.language()).param("body", value.body()).param("id", id)
                    .param("version", input.version()).update();
        } catch (DuplicateKeyException duplicate) {
            throw shortcutTaken();
        }
        if (updated == 0) throw ApiProblemException.conflict("The saved reply was changed by someone else. Reload and try again.");
        if (current.scope() == Scope.TEAM) audit(actor, "SAVED_REPLY_UPDATED", id, value);
        return find(id, user, admin(actor));
    }

    @Transactional
    SavedReplyView archive(Authentication actor, UUID id, boolean archived) {
        UUID user = requireUser(actor);
        Row current = editable(actor, id, user);
        try {
            jdbc.sql("UPDATE saved_replies SET archived = :archived, updated_at = now(), version = version + 1 WHERE id = :id")
                    .param("archived", archived).param("id", id).update();
        } catch (DuplicateKeyException duplicate) {
            // Restoring would collide with an active reply that took over the shortcut meanwhile.
            throw shortcutTaken();
        }
        if (current.scope() == Scope.TEAM) {
            audit.append(AuditActors.type(actor), user, archived ? "SAVED_REPLY_ARCHIVED" : "SAVED_REPLY_RESTORED", "saved_reply", id, null, Map.of());
        }
        return find(id, user, admin(actor));
    }

    /** Counts an insertion into the composer; visible replies only, archived ones are not counted. */
    @Transactional
    void recordUse(Authentication actor, UUID id) {
        UUID user = requireUser(actor);
        int updated = jdbc.sql("""
                UPDATE saved_replies SET usage_count = usage_count + 1, last_used_at = now()
                WHERE id = :id AND NOT archived AND (scope = 'TEAM' OR owner_user_id = :user)
                """).param("id", id).param("user", user).update();
        if (updated == 0) throw ApiProblemException.notFound("Saved reply was not found.");
    }

    private record Row(Scope scope, UUID owner) { }

    private record Valid(String name, String shortcut, String category, String language, String body) { }

    private Row editable(Authentication actor, UUID id, UUID user) {
        Row row = jdbc.sql("SELECT scope, owner_user_id FROM saved_replies WHERE id = :id FOR UPDATE").param("id", id)
                .query((rs, index) -> new Row(Scope.valueOf(rs.getString("scope")), rs.getObject("owner_user_id", UUID.class)))
                .optional().orElseThrow(() -> ApiProblemException.notFound("Saved reply was not found."));
        if (row.scope() == Scope.PERSONAL && !user.equals(row.owner())) throw ApiProblemException.notFound("Saved reply was not found.");
        if (row.scope() == Scope.TEAM && !admin(actor)) throw ApiProblemException.accessDenied();
        return row;
    }

    private SavedReplyView find(UUID id, UUID user, boolean admin) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM saved_replies WHERE id = :id").param("id", id)
                .query((row, index) -> view(row, user, admin)).single();
    }

    private static Valid validate(SavedReplyInput input) {
        String name = trimmed(input.name());
        if (name == null || name.length() > 120) throw ApiProblemException.validationFailed("Name is required (up to 120 characters).");
        String shortcut = trimmed(input.shortcut());
        if (shortcut != null) {
            shortcut = shortcut.startsWith("/") ? shortcut.substring(1) : shortcut;
            shortcut = shortcut.toLowerCase(java.util.Locale.ROOT);
            if (!SHORTCUT.matcher(shortcut).matches()) {
                throw ApiProblemException.validationFailed("Shortcut uses lowercase letters, digits, - and _ (up to 40 characters).");
            }
        }
        String category = trimmed(input.category());
        if (category != null && category.length() > 80) throw ApiProblemException.validationFailed("Category is up to 80 characters.");
        String language = input.language() == null ? "pl" : input.language();
        if (!List.of("pl", "en").contains(language)) throw ApiProblemException.validationFailed("Language must be pl or en.");
        String body = input.body() == null ? "" : input.body().strip();
        if (body.isEmpty() || body.length() > 10_000) throw ApiProblemException.validationFailed("Body is required (up to 10000 characters).");
        return new Valid(name, shortcut, category, language, body);
    }

    private void audit(Authentication actor, String action, UUID id, Valid value) {
        audit.append(AuditActors.type(actor), AuditActors.userId(actor), action, "saved_reply", id, null,
                Map.of("name", value.name(), "shortcut", Objects.requireNonNullElse(value.shortcut(), "")));
    }

    private static SavedReplyView view(ResultSet row, UUID user, boolean admin) throws SQLException {
        Scope scope = Scope.valueOf(row.getString("scope"));
        boolean mine = user.equals(row.getObject("owner_user_id", UUID.class));
        OffsetDateTime used = row.getObject("last_used_at", OffsetDateTime.class);
        return new SavedReplyView(row.getObject("id", UUID.class), scope, mine, row.getString("name"), row.getString("shortcut"),
                row.getString("category"), row.getString("language"), row.getString("body"), row.getBoolean("archived"),
                row.getInt("usage_count"), used == null ? null : used.toInstant(),
                row.getObject("updated_at", OffsetDateTime.class).toInstant(), row.getLong("version"),
                scope == Scope.PERSONAL ? mine : admin);
    }

    private static ApiProblemException shortcutTaken() {
        return ApiProblemException.conflict("Another active saved reply already uses this shortcut.");
    }

    private static String trimmed(String value) {
        if (value == null) return null;
        String result = value.strip();
        return result.isEmpty() ? null : result;
    }

    private static UUID requireUser(Authentication actor) {
        UUID user = AuditActors.userId(actor);
        if (actor == null || !actor.isAuthenticated() || user == null) throw ApiProblemException.authenticationRequired();
        return user;
    }

    private static boolean admin(Authentication actor) {
        return actor.getAuthorities().stream().anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }
}
