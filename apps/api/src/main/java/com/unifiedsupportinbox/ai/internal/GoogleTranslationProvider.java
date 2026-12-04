package com.unifiedsupportinbox.ai.internal;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Google Cloud Translation basic (v2) REST with the key in the {@code x-goog-api-key} header, plain-text format. */
final class GoogleTranslationProvider implements TranslationProvider {

    private final AiProperties properties;
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    GoogleTranslationProvider(AiProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    @Override
    public boolean configured() {
        return properties.hasTranslateKey();
    }

    @Override
    public Result translate(String text, String source, String target) {
        if (!configured()) throw new AiTextProvider.Unavailable("TRANSLATION_NOT_CONFIGURED");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("q", text);
        body.put("target", target);
        if (source != null) body.put("source", source);
        body.put("format", "text");
        URI uri = properties.translateBaseUrl().resolve("/language/translate/v2");
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", properties.googleTranslateApiKey())
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new AiTextProvider.Unavailable("TRANSLATION_PROVIDER_UNREACHABLE");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AiTextProvider.Unavailable("TRANSLATION_PROVIDER_UNREACHABLE");
        }
        int status = response.statusCode();
        if (status == 429 || (status == 403 && response.body().toLowerCase(java.util.Locale.ROOT).contains("limit"))) {
            throw new LimitReached();
        }
        if (status / 100 != 2) throw new AiTextProvider.Unavailable("TRANSLATION_PROVIDER_HTTP_" + status);
        JsonNode translation = json.readTree(response.body()).path("data").path("translations").path(0);
        String translated = translation.path("translatedText").asString("");
        if (translated.isBlank()) throw new AiTextProvider.Unavailable("TRANSLATION_EMPTY_RESPONSE");
        String detected = translation.path("detectedSourceLanguage").asString(null);
        return new Result(translated, detected);
    }
}
