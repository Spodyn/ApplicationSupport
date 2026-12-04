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
        geminiModel = geminiModel == null || geminiModel.isBlank() ? "gemini-flash-latest" : geminiModel.strip();
        geminiBaseUrl = geminiBaseUrl == null ? URI.create("https://generativelanguage.googleapis.com") : geminiBaseUrl;
        translateBaseUrl = translateBaseUrl == null ? URI.create("https://translation.googleapis.com") : translateBaseUrl;
    }

    boolean hasGeminiKey() {
        return geminiApiKey != null && !geminiApiKey.isBlank();
    }

    boolean hasTranslateKey() {
        return googleTranslateApiKey != null && !googleTranslateApiKey.isBlank();
    }
}
