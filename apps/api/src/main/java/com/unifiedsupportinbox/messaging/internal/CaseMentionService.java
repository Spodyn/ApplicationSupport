package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MentionDirectory;
import com.unifiedsupportinbox.messaging.MentionDirectory.Target;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.RichText;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Who can be mentioned in a reply (DEC-RICH-TEXT-001): people seen in the channel first, then the provider's directory. */
@Service
class CaseMentionService {

    private static final int MAX_TARGETS = 500;
    private static final Set<IntegrationProvider> SUPPORTED = EnumSet.of(IntegrationProvider.SLACK, IntegrationProvider.TEAMS,
            IntegrationProvider.TEAMS_PERSONAL, IntegrationProvider.TELEGRAM);

    private final JdbcTemplate jdbc;
    private final List<MentionDirectory> directories;

    CaseMentionService(JdbcTemplate jdbc, List<MentionDirectory> directories) {
        this.jdbc = jdbc;
        this.directories = directories;
    }

    Collection<Target> targets(UUID caseId) {
        record Source(IntegrationProvider provider, UUID integration, UUID channel) { }
        Source source = jdbc.query("SELECT i.provider, c.integration_id, c.channel_id FROM cases c JOIN integrations i ON i.id = c.integration_id WHERE c.id = ?",
                (rs, row) -> new Source(IntegrationProvider.valueOf(rs.getString(1)), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)), caseId)
                .stream().findFirst().orElseThrow(() -> ApiProblemException.notFound("Case not found."));
        if (!SUPPORTED.contains(source.provider())) return List.of();
        var found = new LinkedHashMap<String, Target>();
        var bodies = new ArrayList<String>();
        jdbc.query("""
                SELECT COALESCE(teams.aad_object_id, m.author_external_id), m.author_name, m.kind, m.body, m.body_format
                FROM messages m JOIN cases c ON c.id = m.case_id
                LEFT JOIN teams_user_ids teams ON teams.integration_id = c.integration_id AND teams.user_id = m.author_external_id
                WHERE c.channel_id = ? AND m.deleted_at IS NULL
                ORDER BY COALESCE(m.provider_created_at, m.created_at) DESC, m.id DESC LIMIT 300
                """, rs -> {
            String name = rs.getString(2);
            if ("CUSTOMER".equals(rs.getString(3)) && name != null) add(found, rs.getString(1), name, "PERSON");
            if (MessageBodyFormat.MARKDOWN.name().equals(rs.getString(5))) bodies.add(rs.getString(4));
        }, source.channel());
        Map<String, String> directoryIds = new java.util.HashMap<>();
        if (source.provider() == IntegrationProvider.TEAMS) {
            jdbc.query("SELECT user_id, aad_object_id FROM teams_user_ids WHERE integration_id = ?",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> directoryIds.put(rs.getString(1), rs.getString(2)), source.integration());
        }
        for (String body : bodies) {
            RichText text = RichText.parse(body);
            for (var span : text.spans()) {
                if (span.style() != RichText.Style.MENTION || span.value().startsWith("#")) continue;
                add(found, directoryIds.getOrDefault(span.value(), span.value()), text.text().substring(span.start(), span.end()),
                        span.value().startsWith("!") ? "GROUP" : "PERSON");
            }
        }
        if (source.provider() == IntegrationProvider.SLACK) {
            add(found, "!here", "here", "GROUP");
            add(found, "!channel", "channel", "GROUP");
        }
        for (MentionDirectory directory : directories) {
            if (directory.provider() != source.provider()) continue;
            for (Target target : directory.targets(source.integration())) {
                if (found.size() >= MAX_TARGETS) break;
                add(found, target.id(), target.name(), target.kind());
            }
        }
        return found.values();
    }

    private static void add(Map<String, Target> found, String id, String name, String kind) {
        if (id == null || id.isBlank() || "-".equals(id) || name == null) return;
        String shown = name.replaceAll("\\s+", " ").strip();
        if (shown.startsWith("@")) shown = shown.substring(1);
        if (!shown.isEmpty() && !shown.equals(id)) found.putIfAbsent(id, new Target(id, shown, kind));
    }
}
