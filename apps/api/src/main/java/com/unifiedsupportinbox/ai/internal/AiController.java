package com.unifiedsupportinbox.ai.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** DEC-AI-GEMINI-001 endpoints: status for every signed-in person, settings for administrators, on-click assistance. */
@RestController
class AiController {

    private final AiSettingsService settings;
    private final AiAssistService assist;
    private final JdbcTemplate jdbc;

    AiController(AiSettingsService settings, AiAssistService assist, JdbcTemplate jdbc) {
        this.settings = settings;
        this.assist = assist;
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/ai/status")
    AiSettingsService.Status status() {
        return settings.status();
    }

    @GetMapping("/api/v1/admin/ai/settings")
    AiSettingsService.AdminView adminSettings() {
        return settings.view();
    }

    @PutMapping("/api/v1/admin/ai/settings")
    AiSettingsService.AdminView updateSettings(Authentication actor, @RequestBody AiSettingsService.SettingsInput input) {
        return settings.update(actor, input);
    }

    @PostMapping("/api/v1/cases/{caseId}/ai/summary")
    TextResult summary(@PathVariable UUID caseId) {
        return new TextResult(assist.summary(caseId));
    }

    @PostMapping("/api/v1/cases/{caseId}/ai/reply-suggestion")
    TextResult replySuggestion(@PathVariable UUID caseId, @RequestBody(required = false) SuggestionInput input) {
        return new TextResult(assist.replySuggestion(caseId, input == null ? null : input.draft()));
    }

    /** Urgency flags and topics of the listed Cases, the closing tag first; Cases without either are left out. */
    @GetMapping("/api/v1/cases/ai-insights")
    List<Insight> insights(@RequestParam(name = "caseId", required = false) List<UUID> caseIds) {
        if (caseIds == null) return List.of();
        if (caseIds.size() > 200) throw ApiProblemException.validationFailed("At most 200 Cases at once.");
        if (caseIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT c.id, coalesce(t.tag, i.topic), coalesce(i.urgent, FALSE) FROM cases c
                LEFT JOIN case_ai_insights i ON i.case_id = c.id AND i.status = 'DONE'
                LEFT JOIN case_ai_tags t ON t.case_id = c.id AND t.status = 'DONE' AND t.resolved_at = c.resolved_at
                WHERE c.id = ANY (?) AND (i.case_id IS NOT NULL OR t.tag IS NOT NULL)
                """, (rs, row) -> new Insight(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3)),
                (Object) caseIds.toArray(UUID[]::new));
    }

    record TextResult(String text) {
    }

    record SuggestionInput(String draft) {
    }

    record Insight(UUID caseId, String topic, boolean urgent) {
    }
}
