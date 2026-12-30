package com.unifiedsupportinbox.ai.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * DEC-TRANSLATION-001: translation only when someone clicks. Customer-message language is detected locally; a
 * translation is stored and reused; every provider call first reserves its characters against the hard monthly
 * limit (released again when the call fails). Internal notes, attachments and headers are never translated.
 */
@Service
class TranslationService {

    static final int MAX_CHARS = 5000;
    static final Set<String> LANGUAGES = Set.of("pl", "en", "de", "fr", "es", "it", "pt", "nl", "cs", "sk", "uk", "ru", "lt", "lv",
            "et", "sv", "da", "no", "fi", "hu", "ro", "bg", "hr", "sl", "sr", "el", "tr", "ar", "he", "zh", "ja", "ko", "th");

    private final AiSettingsRepository settings;
    private final TranslationProvider provider;
    private final JdbcTemplate jdbc;

    TranslationService(AiSettingsRepository settings, TranslationProvider provider, JdbcTemplate jdbc) {
        this.settings = settings;
        this.provider = provider;
        this.jdbc = jdbc;
    }

    /** Detected languages and stored translations of a Case's messages; no provider call. */
    CaseTranslations caseTranslations(UUID caseId) {
        String target = settings.interfaceLanguage();
        Map<UUID, Item> items = new java.util.LinkedHashMap<>();
        jdbc.query("""
                SELECT id, words FROM messages
                WHERE case_id = ? AND deleted_at IS NULL AND inbound AND kind = 'CUSTOMER'
                ORDER BY created_at DESC, id DESC LIMIT 200
                """, rs -> {
            String language = LanguageDetector.detect(rs.getString(2));
            if (language != null && !language.equals(target)) {
                UUID id = rs.getObject(1, UUID.class);
                items.put(id, new Item(id, "INBOUND", language, null, null));
            }
        }, caseId);
        Map<UUID, Item> stored = new HashMap<>();
        jdbc.query("""
                SELECT t.message_id, t.direction, t.source_language, t.target_language, t.text FROM message_translations t
                JOIN messages m ON m.id = t.message_id
                WHERE m.case_id = ? AND m.deleted_at IS NULL AND (t.direction = 'OUTBOUND' OR t.target_language = ?)
                """, rs -> {
            UUID id = rs.getObject(1, UUID.class);
            String direction = rs.getString(2);
            Item item = new Item(id, direction, rs.getString(3), rs.getString(4), rs.getString(5));
            if ("INBOUND".equals(direction)) items.put(id, item); else stored.put(id, item);
        }, caseId, target);
        List<Item> result = new ArrayList<>(items.values());
        result.addAll(stored.values());
        return new CaseTranslations(target, result);
    }

    Item translateMessage(UUID messageId, UUID actor) {
        AiSettingsRepository.Settings current = requireEnabled();
        List<String[]> message = jdbc.query("""
                SELECT words, inbound AND kind = 'CUSTOMER' AND deleted_at IS NULL FROM messages WHERE id = ?
                """, (rs, row) -> new String[] {rs.getString(1), String.valueOf(rs.getBoolean(2))}, messageId);
        if (message.isEmpty()) throw ApiProblemException.notFound("Message not found.");
        if (!Boolean.parseBoolean(message.getFirst()[1])) throw ApiProblemException.validationFailed("Only customer messages can be translated.");
        String target = settings.interfaceLanguage();
        Item cached = stored(messageId, "INBOUND", target);
        if (cached != null) return cached;
        String body = clip(message.getFirst()[0]);
        String detected = LanguageDetector.detect(body);
        TranslationProvider.Result result = translate(body, detected, target, current);
        String source = normalized(result.detectedSource() != null ? result.detectedSource() : detected);
        jdbc.update("""
                INSERT INTO message_translations (message_id, direction, source_language, target_language, text, characters, created_by)
                VALUES (?, 'INBOUND', ?, ?, ?, ?, ?)
                ON CONFLICT (message_id, direction, target_language) DO NOTHING
                """, messageId, source, target, result.text(), body.length(), actor);
        Item saved = stored(messageId, "INBOUND", target);
        return saved == null ? new Item(messageId, "INBOUND", source, target, result.text()) : saved;
    }

    /** The agent's reply in the customer's language, shown for review before sending. */
    String preview(String text, String targetLanguage) {
        AiSettingsRepository.Settings current = requireEnabled();
        String target = language(targetLanguage);
        if (text == null || text.isBlank()) throw ApiProblemException.validationFailed("Write the reply first.");
        if (text.length() > MAX_CHARS) throw ApiProblemException.validationFailed("At most " + MAX_CHARS + " characters can be translated.");
        return translate(text, settings.interfaceLanguage(), target, current).text();
    }

    /** Keeps the agent's original of a reply that was sent translated, next to the sent message. */
    void recordOrigin(UUID messageId, UUID actor, String originalText, String targetLanguage) {
        String target = language(targetLanguage);
        if (originalText == null || originalText.isBlank() || originalText.length() > MAX_CHARS) {
            throw ApiProblemException.validationFailed("The original text is missing or too long.");
        }
        List<Boolean> own = jdbc.query("""
                SELECT author_user_id = ? AND kind = 'SUPPORT' AND NOT inbound AND created_at > now() - interval '15 minutes'
                FROM messages WHERE id = ?
                """, (rs, row) -> rs.getBoolean(1), actor, messageId);
        if (own.isEmpty()) throw ApiProblemException.notFound("Message not found.");
        if (!own.getFirst()) throw ApiProblemException.accessDenied();
        int inserted = jdbc.update("""
                INSERT INTO message_translations (message_id, direction, source_language, target_language, text, characters, created_by)
                VALUES (?, 'OUTBOUND', ?, ?, ?, 0, ?)
                ON CONFLICT (message_id, direction, target_language) DO NOTHING
                """, messageId, settings.interfaceLanguage(), target, originalText, actor);
        if (inserted == 0) throw ApiProblemException.conflict("The original is already recorded.");
    }

    private TranslationProvider.Result translate(String text, String source, String target, AiSettingsRepository.Settings current) {
        Instant now = Instant.now();
        if (!settings.reserveTranslation(now, text.length(), current.translationMonthlyLimit())) {
            throw ApiProblemException.rateLimited("The monthly translation limit is reached.");
        }
        try {
            return provider.translate(text, source == null || source.equals(target) ? null : source, target);
        } catch (TranslationProvider.LimitReached limit) {
            settings.releaseTranslation(now, text.length());
            throw ApiProblemException.rateLimited("The translation service limit is reached.");
        } catch (AiTextProvider.Unavailable | IllegalStateException failure) {
            settings.releaseTranslation(now, text.length());
            throw ApiProblemException.providerFailure(failure);
        }
    }

    private AiSettingsRepository.Settings requireEnabled() {
        AiSettingsRepository.Settings current = settings.load();
        if (!current.translationEnabled() || !provider.configured()) throw ApiProblemException.conflict("Translation is turned off.");
        return current;
    }

    private Item stored(UUID messageId, String direction, String target) {
        List<Item> rows = jdbc.query("""
                SELECT source_language, target_language, text FROM message_translations
                WHERE message_id = ? AND direction = ? AND target_language = ?
                """, (rs, row) -> new Item(messageId, direction, rs.getString(1), rs.getString(2), rs.getString(3)),
                messageId, direction, target);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    static String language(String value) {
        String code = value == null ? "" : value.strip().toLowerCase(java.util.Locale.ROOT);
        if (!LANGUAGES.contains(code)) throw ApiProblemException.validationFailed("Choose a supported language.");
        return code;
    }

    private static String normalized(String value) {
        if (value == null) return null;
        String code = value.strip().toLowerCase(java.util.Locale.ROOT);
        int dash = code.indexOf('-');
        if (dash > 0) code = code.substring(0, dash);
        return code.matches("[a-z]{2,3}") ? code : null;
    }

    private static String clip(String body) {
        String text = body == null ? "" : body;
        return text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) : text;
    }

    record Item(UUID messageId, String direction, String sourceLanguage, String targetLanguage, String text) {
    }

    record CaseTranslations(String targetLanguage, List<Item> items) {
    }

}
