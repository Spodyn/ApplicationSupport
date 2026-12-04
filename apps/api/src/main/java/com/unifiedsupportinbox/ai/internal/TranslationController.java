package com.unifiedsupportinbox.ai.internal;

import com.unifiedsupportinbox.audit.AuditActors;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** DEC-TRANSLATION-001 endpoints; nothing is translated unless someone asks. */
@RestController
class TranslationController {

    private final TranslationService translations;

    TranslationController(TranslationService translations) {
        this.translations = translations;
    }

    @GetMapping("/api/v1/cases/{caseId}/translations")
    TranslationService.CaseTranslations caseTranslations(@PathVariable UUID caseId) {
        return translations.caseTranslations(caseId);
    }

    @PostMapping("/api/v1/messages/{messageId}/translation")
    TranslationService.Item translate(@PathVariable UUID messageId, Authentication actor) {
        return translations.translateMessage(messageId, AuditActors.userId(actor));
    }

    @PostMapping("/api/v1/translations/preview")
    PreviewResult preview(@RequestBody PreviewRequest input) {
        return new PreviewResult(translations.preview(input.text(), input.targetLanguage()));
    }

    @PostMapping("/api/v1/messages/{messageId}/translation-origin")
    ResponseEntity<Void> recordOrigin(@PathVariable UUID messageId, @RequestBody OriginInput input, Authentication actor) {
        translations.recordOrigin(messageId, AuditActors.userId(actor), input.originalText(), input.targetLanguage());
        return ResponseEntity.noContent().build();
    }

    record PreviewRequest(String text, String targetLanguage) {
    }

    record PreviewResult(String text) {
    }

    record OriginInput(String originalText, String targetLanguage) {
    }
}
