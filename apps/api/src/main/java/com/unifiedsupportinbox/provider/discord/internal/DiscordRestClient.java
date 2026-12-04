package com.unifiedsupportinbox.provider.discord.internal;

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

/** Discord REST API v10 calls made with the server's bot token (never logged). */
@Component
class DiscordRestClient {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private final HttpClient http;
    private final ObjectMapper json;
    private final String baseUrl;

    DiscordRestClient(ObjectMapper json, @Value("${usi.providers.discord.api-base-url:https://discord.com/api/v10}") String baseUrl) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
        this.json = json;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    record Response(int status, Integer errorCode, JsonNode body, Duration retryAfter) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    Response guild(byte[] token, String guildId) {
        return send(token, HttpRequest.newBuilder(URI.create(baseUrl + "/guilds/" + guildId)).GET());
    }

    Response channels(byte[] token, String guildId) {
        return send(token, HttpRequest.newBuilder(URI.create(baseUrl + "/guilds/" + guildId + "/channels")).GET());
    }

    Response activeThreads(byte[] token, String guildId) {
        return send(token, HttpRequest.newBuilder(URI.create(baseUrl + "/guilds/" + guildId + "/threads/active")).GET());
    }

    /**
     * Posts a plain-text message. Mentions are never resolved ({@code allowed_mentions.parse = []}), and the nonce
     * derived from the delivery idempotency key with {@code enforce_nonce} makes a retried send return the message
     * created by the first attempt instead of a duplicate.
     */
    Response createMessage(byte[] token, String channelId, String content, String replyToMessageId, String nonce) {
        ObjectNode payload = json.createObjectNode().put("content", content).put("nonce", nonce).put("enforce_nonce", true);
        payload.putObject("allowed_mentions").putArray("parse");
        if (replyToMessageId != null) {
            payload.putObject("message_reference").put("message_id", replyToMessageId).put("fail_if_not_exists", false);
        }
        return send(token, HttpRequest.newBuilder(URI.create(baseUrl + "/channels/" + channelId + "/messages"))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8)));
    }

    private Response send(byte[] token, HttpRequest.Builder builder) {
        byte[] prefix = "Bot ".getBytes(StandardCharsets.US_ASCII);
        byte[] header = Arrays.copyOf(prefix, prefix.length + token.length);
        System.arraycopy(token, 0, header, prefix.length, token.length);
        try {
            HttpResponse<byte[]> response = http.send(builder.timeout(REQUEST_TIMEOUT)
                    .header("Authorization", new String(header, StandardCharsets.US_ASCII))
                    .header("User-Agent", "DiscordBot (UnifiedSupportInbox, 1.0)").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            JsonNode body;
            try {
                body = response.body().length == 0 ? null : json.readTree(response.body());
            } catch (JacksonException malformed) {
                body = null;
            }
            Integer code = body != null && body.isObject() && body.path("code").isNumber() ? body.path("code").asInt() : null;
            Duration retryAfter = null;
            if (body != null && body.path("retry_after").isNumber()) {
                retryAfter = Duration.ofMillis(Math.min(3_600_000L, Math.max(0L, (long) (body.path("retry_after").asDouble() * 1000))));
            }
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
}
