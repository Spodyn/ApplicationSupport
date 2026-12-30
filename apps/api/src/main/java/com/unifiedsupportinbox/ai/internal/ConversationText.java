package com.unifiedsupportinbox.ai.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The text an AI request may see: customer and team messages of one Case, oldest first, labelled only "Klient" or
 * "Zespół" (no names, no internal notes, no attachments), bounded so a long conversation keeps its latest part.
 */
@Component
class ConversationText {

    static final int MAX_MESSAGES = 60;
    static final int MAX_MESSAGE_CHARS = 2000;
    static final int MAX_TOTAL_CHARS = 15000;

    private final JdbcTemplate jdbc;

    ConversationText(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean caseExists(UUID caseId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM cases WHERE id = ?", Integer.class, caseId);
        return count != null && count > 0;
    }

    /** The whole conversation (latest part when long), for a summary or a reply suggestion. */
    String conversation(UUID caseId, boolean english) {
        List<String> lines = new ArrayList<>(jdbc.query("""
                SELECT kind, words FROM messages
                WHERE case_id = ? AND deleted_at IS NULL AND kind IN ('CUSTOMER', 'SUPPORT') AND btrim(words) <> ''
                ORDER BY coalesce(provider_created_at, created_at) DESC, id DESC
                LIMIT ?
                """, (rs, row) -> label(rs.getString(1), english) + ": " + clip(rs.getString(2)), caseId, MAX_MESSAGES));
        List<String> kept = new ArrayList<>();
        int total = 0;
        for (String line : lines) {
            if (total + line.length() > MAX_TOTAL_CHARS && !kept.isEmpty()) break;
            kept.add(line);
            total += line.length();
        }
        Collections.reverse(kept);
        return String.join("\n\n", kept);
    }

    /** The first customer messages of a new Case, for classification. */
    String opening(UUID caseId) {
        List<String> bodies = jdbc.queryForList("""
                SELECT words FROM messages
                WHERE case_id = ? AND deleted_at IS NULL AND inbound AND kind = 'CUSTOMER'
                ORDER BY coalesce(provider_created_at, created_at), id
                LIMIT 3
                """, String.class, caseId);
        String text = String.join("\n\n", bodies.stream().map(ConversationText::clip).toList());
        return text.length() > 4000 ? text.substring(0, 4000) : text;
    }

    private static String label(String kind, boolean english) {
        boolean customer = "CUSTOMER".equals(kind);
        if (english) return customer ? "Customer" : "Team";
        return customer ? "Klient" : "Zespół";
    }

    private static String clip(String body) {
        String text = body == null ? "" : body.strip();
        return text.length() > MAX_MESSAGE_CHARS ? text.substring(0, MAX_MESSAGE_CHARS) + "…" : text;
    }
}
