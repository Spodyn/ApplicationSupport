package com.unifiedsupportinbox.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** DEC-AI-GEMINI-001: the Gemini REST call against a local stub — never the real service. */
class GeminiTextProviderTests {

    private static final ObjectMapper JSON = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void sendsTheKeyInAHeaderAndReturnsTheAnswerWithoutThoughtParts() throws Exception {
        AtomicReference<String> key = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<JsonNode> body = new AtomicReference<>();
        GeminiTextProvider provider = provider(200, """
                {"candidates":[{"content":{"parts":[{"text":"thinking","thought":true},{"text":"• Klient prosi o eksport."}]}}]}
                """, key, path, body);
        String text = provider.generate(new AiTextProvider.Request(AiTextProvider.Task.SUMMARY, "Streść", "Klient: eksport",
                List.of(), false, 256));
        assertThat(text).isEqualTo("• Klient prosi o eksport.");
        assertThat(key.get()).isEqualTo("test-only-gemini-key");
        assertThat(path.get()).isEqualTo("/v1beta/models/test-model:generateContent");
        assertThat(body.get().path("systemInstruction").path("parts").path(0).path("text").asString()).isEqualTo("Streść");
        assertThat(body.get().path("generationConfig").path("maxOutputTokens").asInt()).isEqualTo(256);
    }

    @Test
    void aDailyQuotaWaitsForMidnightPacificAndOtherFailuresHaveStableCodes() throws Exception {
        GeminiTextProvider quota = provider(429, "{\"error\":{\"details\":[{\"violations\":[{\"quotaId\":\"GenerateRequestsPerDayPerProjectPerModel-FreeTier\"}]}]}}",
                new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> quota.generate(request())).isInstanceOfSatisfying(AiTextProvider.QuotaExhausted.class,
                exhausted -> assertThat(exhausted.until()).isAfter(Instant.now().plusSeconds(120)));
        stop();
        GeminiTextProvider rejected = provider(403, "{}", new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> rejected.generate(request())).isInstanceOfSatisfying(AiTextProvider.Unavailable.class,
                unavailable -> assertThat(unavailable.code()).isEqualTo("AI_KEY_REJECTED"));
        assertThat(GeminiTextProvider.quotaReset("{\"quotaId\":\"PerMinute\"}", Instant.parse("2026-12-04T10:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-04T10:01:00Z"));
        assertThat(GeminiTextProvider.quotaReset("PerDay", Instant.parse("2026-12-04T10:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-05T08:00:00Z"));
    }

    @Test
    void withoutAKeyNothingIsCalled() {
        var provider = new GeminiTextProvider(new AiProperties("gemini", "", "m", URI.create("http://127.0.0.1:9"), "google", "", null), JSON);
        assertThat(provider.configured()).isFalse();
        assertThatThrownBy(() -> provider.generate(request())).isInstanceOf(AiTextProvider.Unavailable.class);
    }

    private static AiTextProvider.Request request() {
        return new AiTextProvider.Request(AiTextProvider.Task.SUMMARY, "i", "x", List.of(), false, 64);
    }

    private GeminiTextProvider provider(int status, String response, AtomicReference<String> key, AtomicReference<String> path,
            AtomicReference<JsonNode> body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            key.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            path.set(exchange.getRequestURI().getPath());
            body.set(JSON.readTree(exchange.getRequestBody().readAllBytes()));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        return new GeminiTextProvider(new AiProperties("gemini", "test-only-gemini-key", "test-model", base, "google", null, null), JSON);
    }
}
