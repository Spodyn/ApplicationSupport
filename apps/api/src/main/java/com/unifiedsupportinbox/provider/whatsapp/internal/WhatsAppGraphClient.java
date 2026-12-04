package com.unifiedsupportinbox.provider.whatsapp.internal;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * WhatsApp Business Cloud API (Meta Graph API) calls. The access token is only held in short-lived byte arrays and
 * never logged; provider error text is reduced to stable codes.
 */
@Component
class WhatsAppGraphClient {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private final HttpClient http;
    private final ObjectMapper json;
    private final String baseUrl;

    WhatsAppGraphClient(ObjectMapper json,
            @Value("${usi.providers.whatsapp.graph-base-url:https://graph.facebook.com/v23.0}") String baseUrl) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
        this.json = json;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /** Result of one Graph call: HTTP status, the Graph error code (if any) and the parsed body. */
    record Response(int status, Integer errorCode, JsonNode body, Duration retryAfter) {
        boolean ok() {
            return status >= 200 && status < 300 && errorCode == null;
        }
    }

    /** Reads the phone number to prove that the token can act for it; returns its display number when it can. */
    Response phoneNumber(byte[] token, String phoneNumberId) {
        return send(token, HttpRequest.newBuilder(URI.create(baseUrl + "/" + phoneNumberId + "?fields=display_phone_number,verified_name")).GET());
    }

    Response sendText(byte[] token, String phoneNumberId, String to, String body, String contextMessageId) {
        ObjectNode payload = json.createObjectNode()
                .put("messaging_product", "whatsapp")
                .put("recipient_type", "individual")
                .put("to", to)
                .put("type", "text");
        payload.putObject("text").put("preview_url", false).put("body", body);
        if (contextMessageId != null) payload.putObject("context").put("message_id", contextMessageId);
        return send(token, HttpRequest.newBuilder(URI.create(baseUrl + "/" + phoneNumberId + "/messages"))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8)));
    }

    private Response send(byte[] token, HttpRequest.Builder builder) {
        byte[] header = bearer(token);
        try {
            HttpResponse<byte[]> response = http.send(builder.timeout(REQUEST_TIMEOUT)
                    .header("Authorization", new String(header, StandardCharsets.US_ASCII)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            JsonNode body;
            try {
                body = response.body().length == 0 ? null : json.readTree(response.body());
            } catch (JacksonException malformed) {
                body = null;
            }
            Integer code = body != null && body.path("error").path("code").isNumber() ? body.path("error").path("code").asInt() : null;
            Duration retryAfter = response.headers().firstValue("Retry-After").flatMap(WhatsAppGraphClient::seconds).orElse(null);
            return new Response(response.statusCode(), code, body, retryAfter);
        } catch (HttpTimeoutException timeout) {
            return new Response(408, null, null, null);
        } catch (IOException unavailable) {
            return new Response(503, null, null, null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Response(503, null, null, null);
        } finally {
            Arrays.fill(header, (byte) 0);
        }
    }

    private static java.util.Optional<Duration> seconds(String value) {
        try {
            long seconds = Long.parseLong(value.strip());
            return seconds >= 0 && seconds <= 3600 ? java.util.Optional.of(Duration.ofSeconds(seconds)) : java.util.Optional.empty();
        } catch (NumberFormatException invalid) {
            return java.util.Optional.empty();
        }
    }

    private static byte[] bearer(byte[] token) {
        byte[] prefix = "Bearer ".getBytes(StandardCharsets.US_ASCII);
        byte[] header = Arrays.copyOf(prefix, prefix.length + token.length);
        System.arraycopy(token, 0, header, prefix.length, token.length);
        return header;
    }
}
