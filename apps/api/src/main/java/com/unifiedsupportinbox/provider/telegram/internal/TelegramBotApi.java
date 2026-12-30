package com.unifiedsupportinbox.provider.telegram.internal;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Telegram Bot API calls. Telegram puts the bot token in the request path, so neither the URL nor an exception text
 * may be logged or returned; callers only see {@link Response}.
 */
@Component
class TelegramBotApi {

    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration FILE_TIMEOUT = Duration.ofSeconds(90);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;
    private final String baseUrl;

    TelegramBotApi(ObjectMapper json,
            @Value("${usi.providers.telegram.bot-api-base-url:https://api.telegram.org}") String baseUrl) {
        this.json = json;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    /** {@code status} 0 means no answer: the request may or may not have been carried out. */
    record Response(int status, JsonNode result, String description, Duration retryAfter, Long migratedTo) {
        boolean ok() {
            return status == 200;
        }

        boolean unanswered() {
            return status == 0;
        }

        boolean tokenRejected() {
            return status == 401 || status == 404;
        }

        boolean says(String text) {
            return description.contains(text);
        }
    }

    ObjectNode body() {
        return json.createObjectNode();
    }

    Response call(String token, String method, ObjectNode body) {
        return send(token, method, "application/json", BodyPublishers.ofString(body.toString()), CALL_TIMEOUT);
    }

    /** Sends one file; the other fields go as plain form values. */
    Response sendDocument(String token, ObjectNode fields, Path file, String filename, String contentType) throws IOException {
        String boundary = "usi-" + UUID.randomUUID();
        var head = new StringBuilder();
        fields.properties().forEach(field -> head.append("--").append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"").append(field.getKey()).append("\"\r\n\r\n")
                .append(field.getValue().isValueNode() ? field.getValue().asText() : field.getValue().toString()).append("\r\n"));
        String type = contentType == null || !contentType.matches("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+")
                ? "application/octet-stream" : contentType;
        head.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"document\"; filename=\"")
                .append(filename.replaceAll("[\"\\\\\\p{Cntrl}]", "_")).append("\"\r\nContent-Type: ").append(type).append("\r\n\r\n");
        BodyPublisher body = BodyPublishers.concat(BodyPublishers.ofString(head.toString(), StandardCharsets.UTF_8),
                BodyPublishers.ofFile(file), BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        return send(token, "sendDocument", "multipart/form-data; boundary=" + boundary, body, FILE_TIMEOUT);
    }

    /** Downloads a file path returned by getFile; stops as soon as the limit is passed. */
    long download(String token, String filePath, Path target, long limit) throws IOException {
        if (!filePath.matches("[A-Za-z0-9_./-]{1,512}") || filePath.contains("..")) throw new IOException("Invalid file path.");
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/file/bot" + token + "/" + filePath))
                    .timeout(FILE_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body(); var output = Files.newOutputStream(target)) {
                if (response.statusCode() != 200) throw new IOException("Telegram file is unavailable.");
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                for (int read; (read = input.read(buffer)) >= 0;) {
                    total += read;
                    if (total > limit) return total;
                    output.write(buffer, 0, read);
                }
                return total;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted.");
        } catch (IOException | IllegalArgumentException failure) {
            // The original text can carry the request address, which contains the token.
            throw new IOException("Telegram file transfer failed.");
        }
    }

    private Response send(String token, String method, String contentType, BodyPublisher body, Duration timeout) {
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/bot" + token + "/" + method))
                    .timeout(timeout).header("Content-Type", contentType).POST(body).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode answer;
            try {
                answer = json.readTree(response.body());
            } catch (JacksonException malformed) {
                answer = MissingNode.getInstance();
            }
            if (answer == null) answer = MissingNode.getInstance();
            boolean ok = response.statusCode() == 200 && answer.path("ok").asBoolean(false);
            // A 200 without a readable confirmation proves nothing about the send.
            int status = ok ? 200 : response.statusCode() == 200 ? 0 : response.statusCode();
            var parameters = answer.path("parameters");
            return new Response(status, answer.path("result"), answer.path("description").asText(""),
                    parameters.path("retry_after").isIntegralNumber()
                            ? Duration.ofSeconds(Math.clamp(parameters.path("retry_after").asLong(), 1, 3600)) : null,
                    parameters.path("migrate_to_chat_id").isIntegralNumber() ? parameters.path("migrate_to_chat_id").asLong() : null);
        } catch (IOException unavailable) {
            return new Response(0, MissingNode.getInstance(), "", null, null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Response(0, MissingNode.getInstance(), "", null, null);
        }
    }
}
