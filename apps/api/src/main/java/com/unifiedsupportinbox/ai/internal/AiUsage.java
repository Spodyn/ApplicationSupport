package com.unifiedsupportinbox.ai.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DEC-AI-LIMIT-001: every AI request goes through here. Its cost is counted per calendar month (UTC) from the tokens the
 * provider reports, and once the month's limit is reached nothing more is sent. The limit is checked before a request
 * and the cost is known only after it, so the last requests may pass the limit by a fraction of a cent.
 */
@Service
class AiUsage {

    static final int MAX_LIMIT_CENTS = 100_000;
    private static final long MICRO_USD_PER_CENT = 10_000;

    private final JdbcTemplate jdbc;
    private final AiTextProvider provider;
    private final AiProperties properties;
    private final AuditEventStore audit;

    AiUsage(JdbcTemplate jdbc, AiTextProvider provider, AiProperties properties, AuditEventStore audit) {
        this.jdbc = jdbc;
        this.provider = provider;
        this.properties = properties;
        this.audit = audit;
    }

    /** Callers check {@link #limitReached} first; never call it inside a database transaction. */
    String generate(AiTextProvider.Request request) {
        AiTextProvider.Answer answer = provider.generate(request);
        jdbc.update("""
                INSERT INTO ai_usage (month, requests, input_tokens, output_tokens, cost_micro_usd) VALUES (?, 1, ?, ?, ?)
                ON CONFLICT (month) DO UPDATE SET requests = ai_usage.requests + 1,
                    input_tokens = ai_usage.input_tokens + EXCLUDED.input_tokens,
                    output_tokens = ai_usage.output_tokens + EXCLUDED.output_tokens,
                    cost_micro_usd = ai_usage.cost_micro_usd + EXCLUDED.cost_micro_usd
                """, AiSettingsRepository.month(Instant.now()), answer.inputTokens(), answer.outputTokens(),
                properties.price().microUsd(answer.inputTokens(), answer.outputTokens()));
        // Paid for even when nothing useful came back.
        if (answer.text().isEmpty()) throw new AiTextProvider.Unavailable("AI_EMPTY_RESPONSE");
        return answer.text();
    }

    boolean limitReached(Instant now) {
        return month(now).limitReached();
    }

    Month month(Instant now) {
        return jdbc.queryForObject("""
                SELECT s.monthly_limit_cents, coalesce(u.requests, 0), coalesce(u.cost_micro_usd, 0)
                FROM ai_settings s LEFT JOIN ai_usage u ON u.month = ? WHERE s.id = 1
                """, (rs, row) -> new Month(rs.getInt(1), rs.getLong(2), rs.getLong(3)), AiSettingsRepository.month(now));
    }

    /** 0 turns AI off for this company. Repeating the current value changes and records nothing. */
    @Transactional
    Month limit(AuditActorType actorType, UUID actor, int cents) {
        if (cents < 0 || cents > MAX_LIMIT_CENTS) throw ApiProblemException.validationFailed("The limit must be between 0 and 1000 USD.");
        Integer before = jdbc.queryForObject("SELECT monthly_limit_cents FROM ai_settings WHERE id = 1 FOR UPDATE", Integer.class);
        if (before == null || before != cents) {
            // The version stays: it guards the administrator's own form, which does not hold this value.
            jdbc.update("UPDATE ai_settings SET monthly_limit_cents = ? WHERE id = 1", cents);
            audit.appendChange(actorType, actor, "AI_LIMIT_UPDATED", "AI_SETTINGS", AiSettingsService.SETTINGS_ENTITY,
                    Map.of("monthlyLimitCents", before == null ? 0 : before), Map.of("monthlyLimitCents", cents), Map.of());
        }
        return month(Instant.now());
    }

    record Month(int limitCents, long requests, long costMicroUsd) {
        boolean limitReached() {
            return costMicroUsd >= limitCents * MICRO_USD_PER_CENT;
        }
    }
}
