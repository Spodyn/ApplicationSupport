package com.unifiedsupportinbox.provider.teams.internal;

import com.unifiedsupportinbox.integration.SupportAccountOAuth;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationResult;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.ProviderAttachmentException;
import com.unifiedsupportinbox.storage.AttachmentQuarantinedException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * SUPPORT_ACCOUNT delivery: a Microsoft Graph delegated reply under the root message of a standard channel,
 * or a new channel post when the Case covers the whole channel.
 * Never uses the bot. Graph offers no idempotency key, so an unknown outcome is final and is not replayed.
 */
@Component
class TeamsGraphReplies {

    private static final Pattern CHANNEL_ID = Pattern.compile("19:[^/?#\\s]+@thread\\.(tacv2|skype)");
    private static final Pattern MESSAGE_ID = Pattern.compile("[0-9]+");
    private static final Pattern TEAM_ID =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final String UNCONFIRMED = "TEAMS_DELIVERY_UNCONFIRMED";

    private final ConfiguredProviderSecretResolver secrets;
    private final TeamsRouteStore routes;
    private final ObjectMapper json;
    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private final TeamsSupportAccountOAuth accounts;
    private final TeamsOutboundAttachments files;

    TeamsGraphReplies(ConfiguredProviderSecretResolver secrets, TeamsRouteStore routes, ObjectMapper json,
            TeamsSupportAccountOAuth accounts, TeamsOutboundAttachments files,
            @Value("${usi.providers.teams.graph-base-url:https://graph.microsoft.com/v1.0/}") String baseUrl) {
        this.secrets = secrets;
        this.routes = routes;
        this.json = json;
        this.accounts = accounts;
        this.files = files;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    DeliveryResult reply(DeliveryCommand command, String tenantId) {
        JsonNode account = connectedAccount(command.integrationId());
        if (account == null) return DeliveryResult.permanentFailure("SENDER_ACCOUNT_NOT_CONNECTED");
        if (!tenantId.equals(account.path("workspace").asString(""))) {
            return DeliveryResult.permanentFailure("SENDER_ACCOUNT_TENANT_MISMATCH");
        }
        account = current(command.integrationId(), account);
        if (account == null) return DeliveryResult.permanentFailure("TEAMS_AUTH_FAILED");
        URI target = target(command);
        if (target == null) return DeliveryResult.permanentFailure("TEAMS_GRAPH_TARGET_UNAVAILABLE");
        String token = account.path("accessToken").asString("");
        TeamsOutboundAttachments.AccountFiles attachments;
        List<TeamsFilesHttpClient.ChannelFile> shared;
        try {
            attachments = files.accountFiles(command.messageId());
            if (!attachments.files().isEmpty() && !TeamsSupportAccountOAuth.mayShareFiles(account)) {
                return DeliveryResult.permanentFailure("SENDER_ACCOUNT_FILES_NOT_AUTHORIZED");
            }
            shared = files.share(token, routes.graphTeamId(command.integrationId(), command.externalConversationId()),
                    command.externalConversationId(), attachments.files());
        } catch (ProviderAttachmentException failure) {
            return failure.retryable() ? DeliveryResult.transientFailure(failure.errorCode(), failure.retryAfter())
                    : DeliveryResult.permanentFailure(failure.errorCode());
        } catch (AttachmentQuarantinedException failure) {
            return DeliveryResult.permanentFailure("ATTACHMENT_NOT_CLEAN");
        }
        return post(target, token, command, attachments.images(), shared);
    }

    static boolean isMessageId(String value) {
        return matches(MESSAGE_ID, value);
    }

    /** Whether the connected account of this tenant was granted deletion; older connections were not. */
    boolean canDelete(UUID integrationId, String tenantId) {
        JsonNode account = connectedAccount(integrationId);
        return account != null && tenantId.equals(account.path("workspace").asString(""))
                && TeamsSupportAccountOAuth.mayDelete(account);
    }

    /** Graph soft delete of the account's own reply. An unknown outcome waits for the Teams deletion event. */
    MutationResult delete(MutationCommand command, String tenantId) {
        JsonNode account = connectedAccount(command.integrationId());
        if (account == null) return MutationResult.failed("SENDER_ACCOUNT_NOT_CONNECTED");
        if (!tenantId.equals(account.path("workspace").asString(""))) {
            return MutationResult.failed("SENDER_ACCOUNT_TENANT_MISMATCH");
        }
        String channel = command.externalChannelId();
        String reply = command.target().providerMessageRef();
        String team = routes.graphTeamId(command.integrationId(), channel);
        String root = routes.threadRoot(command.messageId());
        boolean post = root == null && routes.channelPost(command.messageId());
        if (!matches(TEAM_ID, team) || !matches(CHANNEL_ID, channel) || !post && !isMessageId(root) || !isMessageId(reply)) {
            return MutationResult.failed("TEAMS_GRAPH_TARGET_UNAVAILABLE");
        }
        if (!TeamsSupportAccountOAuth.mayDelete(account)) return MutationResult.failed("TEAMS_PERMISSION_DENIED");
        account = current(command.integrationId(), account);
        if (account == null) return MutationResult.failed("TEAMS_AUTH_FAILED");
        URI endpoint = URI.create((post ? messagesUrl(team, channel) : repliesUrl(team, channel, root)) + "/" + reply + "/softDelete");
        try {
            var response = http.send(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + account.path("accessToken").asString(""))
                    .header("Content-Type", "application/json")
                    // Without a body Graph answers 411 Length Required.
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status == 429) return MutationResult.retry("TEAMS_RATE_LIMITED", TeamsConnectorClient.retryAfter(response));
            if (status == 408 || status >= 500) return MutationResult.uncertain("TEAMS_MUTATION_UNCONFIRMED");
            if (status == 401 || status == 403) return MutationResult.failed("TEAMS_PERMISSION_DENIED");
            if (status == 404) return MutationResult.failed("TEAMS_MESSAGE_NOT_FOUND");
            return status >= 200 && status < 300 ? MutationResult.confirmed() : MutationResult.failed("TEAMS_MUTATION_REJECTED");
        } catch (java.net.ConnectException unavailable) {
            return MutationResult.retry("TEAMS_CONNECTION_UNAVAILABLE", null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return MutationResult.uncertain("TEAMS_MUTATION_UNCONFIRMED");
        } catch (IOException unknownOutcome) {
            return MutationResult.uncertain("TEAMS_MUTATION_UNCONFIRMED");
        }
    }

    /** The account with a valid access token, or null when Microsoft refuses the renewal. */
    private JsonNode current(UUID integrationId, JsonNode account) {
        return account.path("expiresAt").asLong(0) > Instant.now().getEpochSecond()
                ? account : accounts.renew(integrationId, account).orElse(null);
    }

    private JsonNode connectedAccount(UUID integrationId) {
        byte[] credential = secrets.resolve(SupportAccountOAuth.secretRef(integrationId),
                SupportAccountOAuth.CREDENTIAL_KEY_NAME).orElse(null);
        if (credential == null) return null;
        try {
            return json.readTree(credential);
        } finally {
            Arrays.fill(credential, (byte) 0);
        }
    }

    /** Null unless team, channel and root are all Graph identifiers; a channel-based Case may have no root. */
    private URI target(DeliveryCommand command) {
        String team = routes.graphTeamId(command.integrationId(), command.externalConversationId());
        String channel = command.externalConversationId();
        String root = command.externalThreadKey();
        if (!matches(TEAM_ID, team) || !matches(CHANNEL_ID, channel)) return null;
        // A channel-based Case starts a new thread unless the author replies to a message.
        if (routes.channelMode(command.caseId()) && routes.replyReference(command.messageId()) == null) {
            return URI.create(messagesUrl(team, channel));
        }
        return matches(MESSAGE_ID, root) ? URI.create(repliesUrl(team, channel, root)) : null;
    }

    private String repliesUrl(String team, String channel, String root) {
        return messagesUrl(team, channel) + "/" + root + "/replies";
    }

    private String messagesUrl(String team, String channel) {
        return baseUrl + "/teams/" + team + "/channels/" + TeamsConnectorClient.encode(channel) + "/messages";
    }

    private static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }

    /** Plain text, or escaped HTML that references the images hosted in the same request and the uploaded files. */
    private static Map<String, Object> message(String text, MessageBodyFormat format, List<TeamsOutboundAttachments.HostedImage> images,
            List<TeamsFilesHttpClient.ChannelFile> shared) {
        if (images.isEmpty() && shared.isEmpty() && format != MessageBodyFormat.MARKDOWN) return Map.of("body", Map.of("contentType", "text", "content", text));
        var mentions = new ArrayList<Map<String, Object>>();
        var html = new StringBuilder(TeamsText.graphHtml(RichText.of(text.replaceAll("\\R", "\n"), format), mentions));
        var hosted = new ArrayList<Map<String, String>>();
        for (var image : images) {
            String id = String.valueOf(hosted.size() + 1);
            html.append("<p><img src=\"../hostedContents/").append(id).append("/$value\"></p>");
            hosted.add(Map.of("@microsoft.graph.temporaryId", id, "contentType", image.contentType(),
                    "contentBytes", Base64.getEncoder().encodeToString(image.bytes())));
        }
        var attached = new ArrayList<Map<String, String>>();
        for (var file : shared) {
            html.append("<attachment id=\"").append(file.attachmentId()).append("\"></attachment>");
            attached.add(Map.of("id", file.attachmentId(), "contentType", "reference", "contentUrl", file.url(), "name", file.name()));
        }
        var message = new java.util.LinkedHashMap<String, Object>();
        message.put("body", Map.of("contentType", "html", "content", html.toString()));
        if (!hosted.isEmpty()) message.put("hostedContents", hosted);
        if (!attached.isEmpty()) message.put("attachments", attached);
        if (!mentions.isEmpty()) message.put("mentions", mentions);
        return message;
    }

    private DeliveryResult post(URI endpoint, String token, DeliveryCommand command,
            List<TeamsOutboundAttachments.HostedImage> images, List<TeamsFilesHttpClient.ChannelFile> shared) {
        try {
            byte[] body = json.writeValueAsBytes(message(command.body() == null ? "" : command.body(), command.bodyFormat(), images, shared));
            var response = http.send(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
            return result(response, command);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return DeliveryResult.permanentFailure(UNCONFIRMED);
        } catch (IOException | RuntimeException unknownOutcome) {
            return DeliveryResult.permanentFailure(UNCONFIRMED);
        }
    }

    private DeliveryResult result(HttpResponse<String> response, DeliveryCommand command) {
        int status = response.statusCode();
        if (status == 429) {
            return DeliveryResult.transientFailure("TEAMS_RATE_LIMITED", TeamsConnectorClient.retryAfter(response));
        }
        if (status == 408 || status >= 500) return DeliveryResult.permanentFailure(UNCONFIRMED);
        if (status == 401) return DeliveryResult.permanentFailure("TEAMS_AUTH_FAILED");
        if (status == 403) return DeliveryResult.permanentFailure("TEAMS_PERMISSION_DENIED");
        if (status == 404) return DeliveryResult.permanentFailure("TEAMS_CONVERSATION_NOT_FOUND");
        if (status < 200 || status >= 300) return DeliveryResult.permanentFailure("TEAMS_MESSAGE_REJECTED");
        String reference = json.readTree(response.body()).path("id").asString("");
        if (reference.isBlank()) return DeliveryResult.permanentFailure(UNCONFIRMED);
        command.recordAcceptedBody().accept(reference);
        return DeliveryResult.sent(reference);
    }
}
