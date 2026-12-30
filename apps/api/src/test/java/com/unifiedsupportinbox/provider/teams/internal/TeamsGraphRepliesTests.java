package com.unifiedsupportinbox.provider.teams.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationOutcome;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationTarget;
import com.unifiedsupportinbox.provider.ProviderAttachmentException;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class TeamsGraphRepliesTests {
    private static final String TENANT = "22222222-2222-4222-8222-222222222222";
    private final ObjectMapper json = new ObjectMapper();
    private final List<JsonNode> posts = new ArrayList<>();
    private final TeamsOutboundAttachments files = mock(TeamsOutboundAttachments.class);
    private final TeamsRouteStore routes = mock(TeamsRouteStore.class);
    private HttpServer server;
    private TeamsGraphReplies replies;
    private final List<String> requests = new ArrayList<>();
    private String scope = "ChannelMessage.Send ChannelMessage.ReadWrite";
    private int deleteStatus = 204;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath());
            if (exchange.getRequestURI().getPath().endsWith("/softDelete")) {
                // Graph answers 411 to a POST without a body over HTTP/2.
                boolean empty = exchange.getRequestBody().readAllBytes().length == 0;
                exchange.sendResponseHeaders(empty ? 411 : deleteStatus, -1);
                exchange.close();
                return;
            }
            posts.add(json.readTree(exchange.getRequestBody().readAllBytes()));
            byte[] answer = "{\"id\":\"1700000000101\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(201, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        when(files.accountFiles(any())).thenReturn(new TeamsOutboundAttachments.AccountFiles(List.of(), List.of()));
        var secrets = mock(ConfiguredProviderSecretResolver.class);
        when(secrets.resolve(anyString(), anyString())).thenAnswer(ignored -> Optional.of(("{\"accessToken\":\"synthetic\",\"workspace\":\""
                + TENANT + "\",\"scope\":\"" + scope + "\",\"expiresAt\":9999999999}").getBytes(StandardCharsets.UTF_8)));
        when(routes.graphTeamId(any(), anyString())).thenReturn("55555555-5555-4555-8555-555555555555");
        replies = new TeamsGraphReplies(secrets, routes, json, mock(TeamsSupportAccountOAuth.class), files,
                "http://" + (server.getAddress().getAddress() instanceof java.net.Inet6Address ? "[::1]" : "127.0.0.1")
                        + ":" + server.getAddress().getPort() + "/v1.0/");
    }

    @AfterEach void stop() { server.stop(0); }

    private DeliveryResult reply(String body) {
        return replies.reply(new DeliveryCommand(UUID.randomUUID(), "key", UUID.randomUUID(), IntegrationProvider.TEAMS,
                UUID.randomUUID(), "19:abc@thread.tacv2", "1700000000001", body, MessageBodyFormat.PLAIN_TEXT, "test"), TENANT);
    }

    @Test void imagesTravelInsideTheSharedAccountReplyAndTheTextCannotInjectMarkup() {
        when(files.accountFiles(any())).thenReturn(new TeamsOutboundAttachments.AccountFiles(List.of(
                new TeamsOutboundAttachments.HostedImage("image/png", new byte[] {1, 2, 3}),
                new TeamsOutboundAttachments.HostedImage("image/jpeg", new byte[] {4})), List.of()));

        assertThat(reply("Zobacz <b>to</b>\nnowa linia").providerMessageRef()).isEqualTo("1700000000101");

        var post = posts.getFirst();
        assertThat(post.path("body").path("contentType").asString()).isEqualTo("html");
        assertThat(post.path("body").path("content").asString())
                .contains("Zobacz &lt;b&gt;to&lt;/b&gt;<br>nowa linia")
                .contains("<img src=\"../hostedContents/1/$value\"").contains("<img src=\"../hostedContents/2/$value\"");
        assertThat(post.path("hostedContents")).hasSize(2);
        assertThat(post.path("hostedContents").get(0).path("@microsoft.graph.temporaryId").asString()).isEqualTo("1");
        assertThat(post.path("hostedContents").get(0).path("contentBytes").asString()).isEqualTo("AQID");
        assertThat(post.path("hostedContents").get(1).path("contentType").asString()).isEqualTo("image/jpeg");
    }

    private void withDocument() {
        var pdf = new com.unifiedsupportinbox.storage.AttachmentMetadata(UUID.randomUUID(), UUID.randomUUID(), "key", "oferta.pdf",
                "application/pdf", "application/pdf", 3, "hash", com.unifiedsupportinbox.storage.AttachmentScanStatus.CLEAN, null, null,
                java.time.Instant.now());
        when(files.accountFiles(any())).thenReturn(new TeamsOutboundAttachments.AccountFiles(List.of(), List.of(pdf)));
        when(files.share("synthetic", "55555555-5555-4555-8555-555555555555", "19:abc@thread.tacv2", List.of(pdf))).thenReturn(List.of(
                new TeamsFilesHttpClient.ChannelFile("drive", "item", "11111111-1111-4111-8111-111111111111",
                        "https://acme.sharepoint.com/oferta.pdf", "oferta.pdf")));
    }

    @Test void aDocumentIsAttachedToTheMessageOfTheSharedAccount() {
        scope += " Files.ReadWrite.All";
        withDocument();
        assertThat(reply("W załączniku oferta").providerMessageRef()).isEqualTo("1700000000101");
        var post = posts.getFirst();
        assertThat(post.path("body").path("content").asString()).contains("W załączniku oferta")
                .contains("<attachment id=\"11111111-1111-4111-8111-111111111111\"></attachment>");
        assertThat(post.path("attachments")).hasSize(1);
        assertThat(post.path("attachments").get(0).path("contentType").asString()).isEqualTo("reference");
        assertThat(post.path("attachments").get(0).path("contentUrl").asString()).isEqualTo("https://acme.sharepoint.com/oferta.pdf");
        assertThat(post.path("attachments").get(0).path("name").asString()).isEqualTo("oferta.pdf");
    }

    @Test void aDocumentWithoutTheFilePermissionSendsNothing() {
        withDocument();
        assertThat(reply("text")).isEqualTo(DeliveryResult.permanentFailure("SENDER_ACCOUNT_FILES_NOT_AUTHORIZED"));
        assertThat(requests).isEmpty();
    }

    @Test void aCaseOfTheWholeChannelGetsANewPostUnlessTheAuthorAnswersAMessage() {
        when(routes.channelMode(any())).thenReturn(true);
        assertThat(reply("nowy wpis").providerMessageRef()).isEqualTo("1700000000101");
        when(routes.replyReference(any())).thenReturn("1700000000001");
        assertThat(reply("odpowiedź").providerMessageRef()).isEqualTo("1700000000101");
        String channel = "POST /v1.0/teams/55555555-5555-4555-8555-555555555555/channels/19%3Aabc%40thread.tacv2/messages";
        assertThat(requests).containsExactly(channel, channel + "/1700000000001/replies");
    }

    @Test void aChannelPostOfTheSharedAccountIsDeletedAsAPost() {
        when(routes.channelPost(any())).thenReturn(true);
        assertThat(delete().outcome()).isEqualTo(MutationOutcome.CONFIRMED);
        assertThat(requests).containsExactly("POST /v1.0/teams/55555555-5555-4555-8555-555555555555/channels/19%3Aabc%40thread.tacv2"
                + "/messages/1700000000101/softDelete");
    }

    @Test void aReplyWithoutImagesStaysPlainText() {
        assertThat(reply("a < b").providerMessageRef()).isEqualTo("1700000000101");
        assertThat(posts.getFirst().path("body").path("contentType").asString()).isEqualTo("text");
        assertThat(posts.getFirst().path("body").path("content").asString()).isEqualTo("a < b");
        assertThat(posts.getFirst().has("hostedContents")).isFalse();
    }

    private MutationResult delete() {
        return replies.delete(new MutationCommand(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), IntegrationProvider.TEAMS,
                "19:abc@thread.tacv2", "DELETE", null, MessageBodyFormat.PLAIN_TEXT,
                new MutationTarget("1700000000101", "19:abc@thread.tacv2", null, null, null, "[]", "ref"),
                com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Sender.SUPPORT_ACCOUNT), TENANT);
    }

    @Test void theSharedAccountSoftDeletesExactlyItsOwnReply() {
        when(routes.threadRoot(any())).thenReturn("1700000000001");
        assertThat(replies.canDelete(UUID.randomUUID(), TENANT)).isTrue();
        assertThat(delete().outcome()).isEqualTo(MutationOutcome.CONFIRMED);
        assertThat(requests).containsExactly("POST /v1.0/teams/55555555-5555-4555-8555-555555555555/channels/19%3Aabc%40thread.tacv2"
                + "/messages/1700000000001/replies/1700000000101/softDelete");
        for (var expected : java.util.Map.of(403, "TEAMS_PERMISSION_DENIED", 404, "TEAMS_MESSAGE_NOT_FOUND", 429, "TEAMS_RATE_LIMITED",
                503, "TEAMS_MUTATION_UNCONFIRMED").entrySet()) {
            deleteStatus = expected.getKey();
            assertThat(delete().errorCode()).isEqualTo(expected.getValue());
        }
        deleteStatus = 503;
        assertThat(delete().outcome()).isEqualTo(MutationOutcome.UNCERTAIN);
    }

    @Test void deletionNeedsTheGrantedPermissionTheTenantAndAKnownThread() {
        assertThat(delete().errorCode()).isEqualTo("TEAMS_GRAPH_TARGET_UNAVAILABLE");
        when(routes.threadRoot(any())).thenReturn("1700000000001");
        assertThat(replies.canDelete(UUID.randomUUID(), "another-tenant")).isFalse();
        scope = "ChannelMessage.Send";
        assertThat(replies.canDelete(UUID.randomUUID(), TENANT)).isFalse();
        assertThat(delete().errorCode()).isEqualTo("TEAMS_PERMISSION_DENIED");
        assertThat(requests).isEmpty();
    }

    @Test void anUnsupportedFileSendsNothing() {
        when(files.accountFiles(any())).thenThrow(ProviderAttachmentException.validation("POLICY_ATTACHMENT_COUNT"));
        assertThat(reply("text")).isEqualTo(DeliveryResult.permanentFailure("POLICY_ATTACHMENT_COUNT"));
        assertThat(posts).isEmpty();
    }

    @Test void temporarilyUnavailableStorageIsRetriedBeforeAnythingIsSent() {
        when(files.accountFiles(any())).thenThrow(ProviderAttachmentException.unavailable("TEAMS_FILE_STORAGE_UNAVAILABLE", null));
        assertThat(reply("text")).isEqualTo(DeliveryResult.transientFailure("TEAMS_FILE_STORAGE_UNAVAILABLE", null));
        assertThat(posts).isEmpty();
    }
}
