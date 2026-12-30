package com.unifiedsupportinbox.provider.teamspersonal.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalRepository.Account;
import com.unifiedsupportinbox.storage.AttachmentMetadata;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentQuarantinedException;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends, edits and deletes agent replies as the signed-in personal account (DEC-TEAMS-PERSONAL-001), in chats that are
 * turned on only. Teams documents no idempotency for this API, so an unknown result is never resent automatically.
 */
@Component
class TeamsPersonalMessageDeliveryProvider implements MessageDeliveryProvider {

    static final int MAX_TEXT = 20000;
    private final TeamsPersonalRepository repository;
    private final TeamsPersonalAccounts accounts;
    private final JsonMapper json;
    private final AttachmentMetadataCatalog attachments;
    private final ObjectProvider<AttachmentObjectStorage> objects;
    private final ObjectProvider<AttachmentSecurityService> scanner;

    TeamsPersonalMessageDeliveryProvider(TeamsPersonalRepository repository, TeamsPersonalAccounts accounts,
            AttachmentMetadataCatalog attachments, ObjectProvider<AttachmentObjectStorage> objects,
            ObjectProvider<AttachmentSecurityService> scanner, JsonMapper json) {
        this.json = json;
        this.objects = objects;
        this.scanner = scanner;
        this.repository = repository;
        this.accounts = accounts;
        this.attachments = attachments;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.TEAMS_PERSONAL;
    }

    @Override
    public boolean supportsSupportAccount(IntegrationProvider provider) {
        return false;
    }

    @Override
    public DeliveryResult deliver(DeliveryCommand command) {
        if (command.acceptedBodyRef() != null) return DeliveryResult.sent(command.acceptedBodyRef());
        Account account = repository.find(command.integrationId()).orElse(null);
        if (account == null) return DeliveryResult.permanentFailure("TEAMS_PERSONAL_ACCOUNT_REMOVED");
        if (!"ENABLED".equals(account.status())) return DeliveryResult.permanentFailure("TEAMS_PERSONAL_ACCOUNT_DISABLED");
        List<AttachmentMetadata> files = attachments.findByMessageId(command.messageId());
        var content = TeamsPersonalAccounts.Content.of(command.body() == null ? "" : command.body(), command.bodyFormat());
        String body = content.text();
        if (body.isBlank() && files.isEmpty()) return DeliveryResult.permanentFailure("MESSAGE_EMPTY");
        if (body.length() > MAX_TEXT) return DeliveryResult.permanentFailure("MESSAGE_TOO_LONG");
        String chat = command.externalConversationId();
        JsonNode answer;
        try {
            answer = files.isEmpty()
                    ? accounts.message(command.integrationId(), "send", chat, null, content, clientId(command.idempotencyKey()))
                    : sendFiles(command, content, files);
        } catch (AttachmentQuarantinedException rejected) {
            return DeliveryResult.permanentFailure("ATTACHMENT_NOT_CLEAN");
        } catch (IOException unreadable) {
            return DeliveryResult.transientFailure("ATTACHMENT_STORAGE_UNAVAILABLE", Duration.ofSeconds(30));
        } catch (TeamsPersonalAccounts.NotConnected nothingSent) {
            return DeliveryResult.transientFailure("PROVIDER_UNAVAILABLE", Duration.ofSeconds(15));
        } catch (TeamsPersonalBridge.Unavailable unknown) {
            return DeliveryResult.permanentFailure("TEAMS_PERSONAL_DELIVERY_UNCERTAIN");
        }
        String id = answer.path("messageId").asText("");
        if (answer.path("ok").asBoolean() && id.matches("[0-9]{1,20}")) {
            if (command.recordAcceptedBody() != null) command.recordAcceptedBody().accept(id);
            if (command.recordMutationTarget() != null) {
                command.recordMutationTarget().accept(new MutationTarget(id, chat, account.accountRef(), null, "personalChat", documents(answer, id), null));
            }
            return DeliveryResult.sent(id);
        }
        return switch (answer.path("error").asText("UNCERTAIN")) {
            case "NOT_CONNECTED" -> DeliveryResult.transientFailure("PROVIDER_UNAVAILABLE", Duration.ofSeconds(15));
            // Every file is stored at Teams before the first message, so nothing was sent when one could not be.
            case "UPLOAD_FAILED" -> DeliveryResult.transientFailure("PROVIDER_UNAVAILABLE", Duration.ofSeconds(30));
            case "RATE_LIMITED" -> DeliveryResult.transientFailure("PROVIDER_RATE_LIMITED", Duration.ofSeconds(30));
            case "UNAUTHORIZED" -> DeliveryResult.permanentFailure("TEAMS_PERSONAL_SIGNED_OUT");
            case "CHAT_NOT_APPROVED" -> DeliveryResult.permanentFailure("TEAMS_PERSONAL_CHAT_DISABLED");
            case "FORBIDDEN", "NOT_FOUND" -> DeliveryResult.permanentFailure("TEAMS_PERSONAL_CHAT_UNAVAILABLE");
            case "REJECTED" -> DeliveryResult.permanentFailure("TEAMS_PERSONAL_DELIVERY_REJECTED");
            default -> DeliveryResult.permanentFailure("TEAMS_PERSONAL_DELIVERY_UNCERTAIN");
        };
    }

    /** The other Teams messages of this reply: Teams shows each document only as a message of its own. */
    private static String documents(JsonNode answer, String first) {
        var ids = new ArrayList<String>();
        for (JsonNode id : answer.path("messageIds")) {
            String value = id.asText("");
            if (value.matches("[0-9]{1,20}") && !value.equals(first)) ids.add('"' + value + '"');
        }
        return "[" + String.join(",", ids) + "]";
    }

    /** The text and all images are one Teams message; documents follow it. */
    private JsonNode sendFiles(DeliveryCommand command, TeamsPersonalAccounts.Content content, List<AttachmentMetadata> files) throws IOException {
        var storage = objects.getIfUnique();
        var security = scanner.getIfUnique();
        if (storage == null || security == null) throw new IOException("storage");
        Path directory = Files.createTempDirectory("usi-teams-out-");
        try {
            var prepared = new ArrayList<TeamsPersonalAccounts.OutgoingFile>();
            for (AttachmentMetadata file : files) {
                AttachmentMetadata clean = security.requireClean(file.id());
                Path target = directory.resolve(Integer.toString(prepared.size()));
                try (var input = storage.open(clean.storageKey())) {
                    Files.copy(input, target);
                } catch (RuntimeException unavailable) {
                    throw new IOException(unavailable);
                }
                prepared.add(new TeamsPersonalAccounts.OutgoingFile(target, clean.originalFilename(), clean.detectedContentType()));
            }
            return accounts.sendFiles(command.integrationId(), command.externalConversationId(), content, prepared,
                    clientId(command.idempotencyKey()));
        } finally {
            for (int index = 0; index < files.size(); index++) Files.deleteIfExists(directory.resolve(Integer.toString(index)));
            Files.deleteIfExists(directory);
        }
    }

    @Override
    public MutationResult react(ReactionCommand command) {
        try {
            JsonNode answer = accounts.react(command.integrationId(), command.conversationId(), command.providerMessageRef(),
                    command.emoji(), command.active());
            return answer.path("ok").asBoolean() ? MutationResult.confirmed() : MutationResult.failed("REACTION_REJECTED");
        } catch (TeamsPersonalAccounts.NotConnected | TeamsPersonalBridge.Unavailable unavailable) {
            return MutationResult.failed("PROVIDER_UNAVAILABLE");
        }
    }

    /** Editing would send the text without its files, so such a reply can only be deleted. */
    @Override
    public MutationCapability mutationCapability(MutationTarget target, boolean hasAttachments, boolean hasText) {
        boolean known = "personalChat".equals(target.contextType());
        String reason = known ? null : "PROVIDER_TARGET_UNAVAILABLE";
        return new MutationCapability(known && !hasAttachments, known, known && hasAttachments ? "IMAGE_REPLY_NOT_EDITABLE" : reason, reason);
    }

    @Override
    public MutationResult mutate(MutationCommand command) {
        boolean edit = "EDIT".equals(command.action());
        if (edit && command.body().length() > MAX_TEXT) return MutationResult.failed("MESSAGE_TOO_LONG");
        JsonNode answer;
        try {
            if (!edit) {
                for (String document : json.readValue(java.util.Objects.requireNonNullElse(command.target().attachmentPayload(), "[]"), String[].class)) {
                    JsonNode removed = accounts.message(command.integrationId(), "delete", command.target().conversationId(), document, null, null);
                    if (!removed.path("ok").asBoolean() && !"NOT_FOUND".equals(removed.path("error").asText())) return failed(removed);
                }
            }
            answer = accounts.message(command.integrationId(), edit ? "edit" : "delete", command.target().conversationId(),
                    command.target().providerMessageRef(), edit ? TeamsPersonalAccounts.Content.of(command.body(), command.bodyFormat()) : null, null);
        } catch (TeamsPersonalAccounts.NotConnected nothingSent) {
            return MutationResult.retry("PROVIDER_UNAVAILABLE", Duration.ofSeconds(15));
        } catch (TeamsPersonalBridge.Unavailable unknown) {
            return MutationResult.uncertain("MUTATION_OUTCOME_UNKNOWN");
        }
        return answer.path("ok").asBoolean() ? MutationResult.confirmed() : failed(answer);
    }

    private static MutationResult failed(JsonNode answer) {
        return switch (answer.path("error").asText("UNCERTAIN")) {
            case "NOT_CONNECTED" -> MutationResult.retry("PROVIDER_UNAVAILABLE", Duration.ofSeconds(15));
            case "RATE_LIMITED" -> MutationResult.retry("PROVIDER_RATE_LIMITED", Duration.ofSeconds(30));
            case "UNAUTHORIZED" -> MutationResult.failed("TEAMS_PERSONAL_SIGNED_OUT");
            case "CHAT_NOT_APPROVED" -> MutationResult.failed("TEAMS_PERSONAL_CHAT_DISABLED");
            case "FORBIDDEN", "NOT_FOUND" -> MutationResult.failed("TEAMS_PERSONAL_CHAT_UNAVAILABLE");
            case "REJECTED" -> MutationResult.failed("TEAMS_PERSONAL_DELIVERY_REJECTED");
            default -> MutationResult.uncertain("MUTATION_OUTCOME_UNKNOWN");
        };
    }

    /** Teams client message ids are decimal numbers; the same reply always gets the same one. */
    static String clientId(String idempotencyKey) {
        return new BigInteger(TeamsPersonalInbound.hash(String.valueOf(idempotencyKey)).substring(0, 15), 16).toString();
    }
}
