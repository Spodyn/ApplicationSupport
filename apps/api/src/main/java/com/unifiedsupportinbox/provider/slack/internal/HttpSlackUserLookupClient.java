package com.unifiedsupportinbox.provider.slack.internal;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class HttpSlackUserLookupClient implements SlackUserLookupClient {

    private static final URI USERS_INFO_ENDPOINT = URI.create("https://slack.com/api/users.info");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final URI endpoint;

    @Autowired
    HttpSlackUserLookupClient(ObjectMapper objectMapper) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(), objectMapper, USERS_INFO_ENDPOINT);
    }

    HttpSlackUserLookupClient(HttpClient httpClient, ObjectMapper objectMapper, URI endpoint) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.endpoint = endpoint;
    }

    @Override
    public Optional<String> displayName(byte[] botToken, String userId) {
        if (botToken == null || botToken.length == 0 || userId == null || !userId.matches("[UW][A-Z0-9]{2,40}")) {
            return Optional.empty();
        }
        JsonNode json = get(botToken, URI.create(endpoint + "?user=" + URLEncoder.encode(userId, StandardCharsets.UTF_8)));
        if (json == null) return Optional.empty();
        return name(json.path("user"));
    }

    private static Optional<String> name(JsonNode user) {
        JsonNode profile = user.path("profile");
        for (String candidate : new String[] {
                profile.path("display_name").asText(""),
                profile.path("real_name").asText(""),
                user.path("real_name").asText(""),
                user.path("name").asText("")}) {
            if (!candidate.isBlank()) return Optional.of(candidate.strip());
        }
        return Optional.empty();
    }

    @Override
    public Map<String, String> userGroups(byte[] botToken) {
        if (botToken == null || botToken.length == 0) return Map.of();
        JsonNode json = get(botToken, endpoint.resolve("usergroups.list"));
        var groups = new HashMap<String, String>();
        if (json != null) for (JsonNode group : json.path("usergroups")) {
            String handle = group.path("handle").asText(group.path("name").asText(""));
            if (!handle.isBlank()) groups.put(group.path("id").asText(), handle.strip());
        }
        return groups;
    }

    @Override
    public Map<String, String> people(byte[] botToken) {
        var people = new java.util.LinkedHashMap<String, String>();
        if (botToken == null || botToken.length == 0) return people;
        String cursor = "";
        for (int page = 0; page < 5; page++) {
            JsonNode json = get(botToken, endpoint.resolve("users.list?limit=200&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8)));
            if (json == null) break;
            for (JsonNode member : json.path("members")) {
                if (member.path("deleted").asBoolean(false) || member.path("is_bot").asBoolean(false) || "USLACKBOT".equals(member.path("id").asText())) continue;
                name(member).ifPresent(name -> people.put(member.path("id").asText(), name));
            }
            cursor = json.path("response_metadata").path("next_cursor").asText("");
            if (cursor.isBlank()) break;
        }
        return people;
    }

    /** Null unless Slack answered with {@code "ok": true}. */
    private JsonNode get(byte[] botToken, URI address) {
        byte[] authorization = new byte["Bearer ".length() + botToken.length];
        try {
            System.arraycopy("Bearer ".getBytes(StandardCharsets.US_ASCII), 0, authorization, 0, "Bearer ".length());
            System.arraycopy(botToken, 0, authorization, "Bearer ".length(), botToken.length);
            HttpRequest request = HttpRequest.newBuilder(address)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", new String(authorization, StandardCharsets.US_ASCII))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body() == null) {
                return null;
            }
            JsonNode json = objectMapper.readTree(response.body());
            return json.path("ok").asBoolean(false) ? json : null;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | JacksonException | IllegalArgumentException exception) {
            return null;
        } finally {
            Arrays.fill(authorization, (byte) 0);
        }
    }
}
