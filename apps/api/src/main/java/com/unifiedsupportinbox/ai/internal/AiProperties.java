package com.unifiedsupportinbox.ai.internal;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Provider wiring for DEC-AI-GEMINI-001 and DEC-TRANSLATION-001. Keys are server secrets (configtree files in
 * staging and production); {@code fake} providers serve tests and CI without any network call.
 */
@ConfigurationProperties("usi.ai")
public record AiProperties(
        String provider,
        String geminiApiKey,
        String geminiModel,
        URI geminiBaseUrl,
        String translationProvider,
        String googleTranslateApiKey,
        URI translateBaseUrl) {

    public AiProperties {
        provider = provider == null || provider.isBlank() ? "gemini" : provider.strip().toLowerCase(java.util.Locale.ROOT);
        translationProvider = translationProvider == null || translationProvider.isBlank()
                ? "google" : translationProvider.strip().toLowerCase(java.util.Locale.ROOT);
        geminiModel = geminiModel == null || geminiModel.isBlank() ? "gemini-3.1-flash-lite" : geminiModel.strip();
        geminiBaseUrl = geminiBaseUrl == null ? URI.create("https://generativelanguage.googleapis.com") : geminiBaseUrl;
        translateBaseUrl = translateBaseUrl == null ? URI.create("https://translation.googleapis.com") : translateBaseUrl;
    }

    /** Google's paid prices from January 2027; an unknown model counts as the dearest one, so a limit is never passed unseen. */
    Price price() {
        return switch (geminiModel) {
            case "gemini-3.1-flash-lite" -> new Price(0.25, 1.50);
            case "gemini-3.5-flash-lite" -> new Price(0.30, 2.50);
            default -> new Price(1.50, 7.50);
        };
    }

    /** USD per million tokens, which equals millionths of a dollar per token. */
    record Price(double input, double output) {
        long microUsd(long inputTokens, long outputTokens) {
            return (long) Math.ceil(inputTokens * input + outputTokens * output);
        }
    }

    boolean hasGeminiKey() {
        return geminiApiKey != null && !geminiApiKey.isBlank();
    }

    boolean hasTranslateKey() {
        return googleTranslateApiKey != null && !googleTranslateApiKey.isBlank();
    }
}
