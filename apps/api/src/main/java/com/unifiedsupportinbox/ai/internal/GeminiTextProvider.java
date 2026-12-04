package com.unifiedsupportinbox.ai.internal;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Google Gemini {@code generateContent} (REST v1beta) with the key in the {@code x-goog-api-key} header. A 429 whose
 * quota is per day means the free daily limit is used up until midnight Pacific time; any other 429 is a short
 * per-minute limit.
 */
final class GeminiTextProvider implements AiTextProvider {

    private static final ZoneId QUOTA_ZONE = ZoneId.of("America/Los_Angeles");

    private final AiProperties properties;
    private final ObjectMapper json;
    private final HttpClient client;

    GeminiTextProvider(AiProperties properties, ObjectMapper json) {
        this(properties, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    GeminiTextProvider(AiProperties properties, ObjectMapper json, HttpClient client) {
        this.properties = properties;
        this.json = json;
        this.client = client;
    }

    @Override
    public boolean configured() {
        return properties.hasGeminiKey();
    }

    @Override
    public String displayName() {
        return "Google Gemini";
    }

    @Override
    public String generate(Request request) {
        if (!configured()) throw new Unavailable("AI_NOT_CONFIGURED");
        Map<String, Object> generation = new LinkedHashMap<>();
        generation.put("temperature", 0.3);
        generation.put("maxOutputTokens", request.maxOutputTokens());
        if (request.json()) generation.put("responseMimeType", "application/json");
        Map<String, Object> body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", request.instruction()))),
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", request.input())))),
                "generationConfig", generation);
        URI uri = properties.geminiBaseUrl().resolve("/v1beta/models/" + properties.geminiModel() + ":generateContent");
        HttpRequest http = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(45))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", properties.geminiApiKey())
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        HttpResponse<String> response;
        try {
            response = client.send(http, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new Unavailable("AI_PROVIDER_UNREACHABLE");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new Unavailable("AI_PROVIDER_UNREACHABLE");
        }
        int status = response.statusCode();
        if (status == 429) throw new QuotaExhausted(quotaReset(response.body(), Instant.now()));
        if (status == 400 && response.body().contains("API_KEY_INVALID")) throw new Unavailable("AI_KEY_INVALID");
        if (status == 401 || status == 403) throw new Unavailable("AI_KEY_REJECTED");
        if (status / 100 != 2) throw new Unavailable("AI_PROVIDER_HTTP_" + status);
        return text(json.readTree(response.body()));
    }

    static Instant quotaReset(String body, Instant now) {
        if (body != null && body.contains("PerDay")) {
            LocalDate tomorrow = now.atZone(QUOTA_ZONE).toLocalDate().plusDays(1);
            return tomorrow.atStartOfDay(QUOTA_ZONE).toInstant();
        }
        return now.plusSeconds(60);
    }

    static String text(JsonNode response) {
        JsonNode parts = response.path("candidates").path(0).path("content").path("parts");
        StringBuilder text = new StringBuilder();
        for (JsonNode part : parts) {
            if (part.path("thought").asBoolean(false)) continue;
            text.append(part.path("text").asString(""));
        }
        String result = text.toString().strip();
        if (result.isEmpty()) throw new Unavailable("AI_EMPTY_RESPONSE");
        return result;
    }
}
