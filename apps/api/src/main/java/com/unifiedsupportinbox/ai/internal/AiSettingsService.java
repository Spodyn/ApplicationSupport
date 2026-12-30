package com.unifiedsupportinbox.ai.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Administrator switches for AI and translation (both off by default); every change is audited without secrets. */
@Service
class AiSettingsService {

    static final UUID SETTINGS_ENTITY = UUID.nameUUIDFromBytes("usi:ai_settings".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    static final int MAX_TOPICS = 30;
    static final int MAX_TOPIC_LENGTH = 60;

    private final AiSettingsRepository settings;
    private final AiTextProvider ai;
    private final TranslationProvider translation;
    private final AiQuotaGuard quota;
    private final AuditEventStore audit;
    private final AiUsage usage;

    AiSettingsService(AiSettingsRepository settings, AiTextProvider ai, TranslationProvider translation, AiQuotaGuard quota,
            AuditEventStore audit, AiUsage usage) {
        this.settings = settings;
        this.ai = ai;
        this.translation = translation;
        this.quota = quota;
        this.audit = audit;
        this.usage = usage;
    }

    AdminView view() {
        AiSettingsRepository.Settings current = settings.load();
        Instant now = Instant.now();
        long used = settings.translationUsage(now);
        AiUsage.Month month = usage.month(now);
        return new AdminView(current.aiEnabled(), current.translationEnabled(), current.translationMonthlyLimit(), current.topics(),
                current.version(), ai.configured(), ai.displayName(), quota.exhausted(now), translation.configured(), used,
                used * 100 >= current.translationMonthlyLimit() * 80L, current.tagOnClose(),
                month.limitCents(), month.costMicroUsd(), month.requests(), month.limitReached());
    }

    Status status() {
        AiSettingsRepository.Settings current = settings.load();
        Instant now = Instant.now();
        boolean translationAvailable = current.translationEnabled() && translation.configured();
        return new Status(current.aiEnabled() && ai.configured(), quota.exhausted(now), translationAvailable,
                translationAvailable && settings.translationUsage(now) >= current.translationMonthlyLimit(),
                settings.interfaceLanguage(), current.topics(), current.tagOnClose() && ai.configured(),
                usage.limitReached(now));
    }

    @Transactional
    AdminView update(Authentication actor, SettingsInput input) {
        if (input == null || input.version() == null) throw ApiProblemException.validationFailed("Version is required.");
        int limit = input.translationMonthlyLimit() == null ? 500_000 : input.translationMonthlyLimit();
        if (limit < 1000 || limit > 100_000_000) {
            throw ApiProblemException.validationFailed("The monthly limit must be between 1,000 and 100,000,000 characters.");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<String> topics = (input.topics() == null ? List.<String>of() : input.topics()).stream()
                .map(topic -> topic == null ? "" : topic.strip())
                .filter(topic -> !topic.isEmpty())
                .filter(topic -> seen.add(topic.toLowerCase(Locale.ROOT)))
                .toList();
        if (topics.size() > MAX_TOPICS || topics.stream().anyMatch(topic -> topic.length() > MAX_TOPIC_LENGTH)) {
            throw ApiProblemException.validationFailed("At most " + MAX_TOPICS + " topics of up to " + MAX_TOPIC_LENGTH + " characters.");
        }
        AiSettingsRepository.Settings before = settings.load();
        // Clients from before the switch existed leave it out, which must not turn it off.
        boolean tagOnClose = input.tagOnClose() == null ? before.tagOnClose() : input.tagOnClose();
        if (tagOnClose && topics.isEmpty()) throw ApiProblemException.validationFailed("Tagging closed Cases needs at least one tag.");
        var next = new AiSettingsRepository.Settings(Boolean.TRUE.equals(input.aiEnabled()), Boolean.TRUE.equals(input.translationEnabled()),
                limit, topics, before.version(), before.updatedAt(), tagOnClose);
        settings.update(next, input.version(), AuditActors.userId(actor))
                .orElseThrow(() -> ApiProblemException.conflict("The settings changed meanwhile. Refresh and try again."));
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("aiEnabled", next.aiEnabled());
        metadata.put("translationEnabled", next.translationEnabled());
        metadata.put("translationMonthlyLimit", limit);
        metadata.put("topicCount", topics.size());
        metadata.put("tagOnClose", tagOnClose);
        audit.appendChange(AuditActors.type(actor), AuditActors.userId(actor), "AI_SETTINGS_UPDATED", "AI_SETTINGS", SETTINGS_ENTITY, before, next, metadata);
        return view();
    }

    record SettingsInput(Boolean aiEnabled, Boolean translationEnabled, Integer translationMonthlyLimit, List<String> topics, Long version,
            Boolean tagOnClose) {
    }

    record AdminView(boolean aiEnabled, boolean translationEnabled, int translationMonthlyLimit, List<String> topics, long version,
            boolean aiConfigured, String aiProvider, boolean aiQuotaExhausted, boolean translationConfigured,
            long translationUsedThisMonth, boolean translationWarning, boolean tagOnClose, int aiLimitCents, long aiCostMicroUsd,
            long aiRequestsThisMonth, boolean aiLimitReached) {
    }

    record Status(boolean aiAvailable, boolean aiQuotaExhausted, boolean translationAvailable, boolean translationLimitReached,
            String targetLanguage, List<String> topics, boolean caseTagsAvailable, boolean aiLimitReached) {
    }
}
