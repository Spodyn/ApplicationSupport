package com.unifiedsupportinbox.provider.teamspersonal.internal;

import static com.unifiedsupportinbox.InboundEventOutcomeStore.INACTIVE_CHANNEL;
import static com.unifiedsupportinbox.InboundEventOutcomeStore.UNMAPPED_CHANNEL;
import static com.unifiedsupportinbox.InboundEventOutcomeStore.UNSUPPORTED_PROVIDER_EVENT;

import com.unifiedsupportinbox.InboundEventOutcomeStore;
import com.unifiedsupportinbox.InboundEventProcessor;
import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.InboundEventStore.InboundEvent;
import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.integration.IntegrationHealthReporter;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.provider.internal.HtmlRichText;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Mutation;
import com.unifiedsupportinbox.messaging.MessageReactions;
import com.unifiedsupportinbox.messaging.MessageReactions.Reaction;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalRepository.Account;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Stores what the bridge reports (DEC-TEAMS-PERSONAL-001) and turns it into Case messages. Chats are discovered
 * switched off. A message is stored only when its chat is turned on at that moment, so nothing of any other chat
 * reaches the database. All messages of one chat join its active Case.
 */
@Component
class TeamsPersonalInbound {

    static final String PROVIDER = "TEAMS_PERSONAL";
    static final int MAX_ATTEMPTS = 8;
    private static final int MAX_IMAGES = 10;
    private final TeamsPersonalRepository accounts;
    private final InboundEventStore events;
    private final InboundEventProcessor processor;
    private final InboundEventOutcomeStore outcomes;
    private final ChannelDiscovery discovery;
    private final ChannelIngestionPolicy channels;
    private final ObjectProvider<InboundMessageCommandHandler> handlers;
    private final MessageReactions reactions;
    private final IntegrationHealthReporter health;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    TeamsPersonalInbound(TeamsPersonalRepository accounts, InboundEventStore events, InboundEventProcessor processor,
            InboundEventOutcomeStore outcomes, ChannelDiscovery discovery, ChannelIngestionPolicy channels,
            ObjectProvider<InboundMessageCommandHandler> handlers, MessageReactions reactions, IntegrationHealthReporter health,
            ObjectMapper json, PlatformTransactionManager transactions) {
        this.accounts = accounts;
        this.events = events;
        this.processor = processor;
        this.outcomes = outcomes;
        this.discovery = discovery;
        this.channels = channels;
        this.handlers = handlers;
        this.reactions = reactions;
        this.health = health;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
    }

    void discover(Account account, JsonNode chats) {
        tx.executeWithoutResult(status -> chats.forEach(chat -> {
            String id = chat.path("id").asText("");
            if (!chatId(id)) return;
            String name = clean(chat.path("name").asText(""));
            if (name.isEmpty()) {
                // Teams names a private one-to-one chat only once the other person writes. A real name is kept, but a
                // placeholder follows a corrected kind of chat.
                String suffix = " chat " + hash(id).substring(0, 6);
                String known = accounts.chatName(account.integrationId(), id).orElse(null);
                if (known != null && !known.equals("Private" + suffix) && !known.equals("Group" + suffix)) return;
                name = ("oneOnOne".equals(chat.path("type").asText()) ? "Private" : "Group") + suffix;
            }
            discovery.upsert(new DiscoveredChannel(account.integrationId(), id, name, ChannelGroupingStrategy.TEAMS_PERSONAL_CHAT,
                    true, null, json.createObjectNode().put("teamsPersonalChat", chat.path("type").asText("")).toString(),
                    account.defaultCustomerId()));
        }));
    }

    private static final String ATTACHMENT_NOTE = "[Attachment — only images are imported from personal Teams]";

    void accept(Account account, JsonNode event) {
        String chat = event.path("chat").asText("");
        String messageId = event.path("messageId").asText("");
        String kind = event.path("kind").asText("");
        if (!chatId(chat) || !messageId.matches("[0-9]{1,20}")) return;
        if ("reactions".equals(kind)) {
            acceptReactions(account, chat, messageId, event);
            return;
        }
        String text = event.path("text").asText("").strip();
        if (event.path("attachments").asInt(0) > 0) {
            text = (text + "\n" + ATTACHMENT_NOTE).strip();
        }
        String html = event.path("html").asText("");
        var shared = new StringBuilder();
        for (JsonNode file : event.path("files")) {
            String name = clean(file.path("name").asText(""));
            String url = file.path("url").asText("");
            if (name.isEmpty()) continue;
            text = (text + "\n\uD83D\uDCCE " + name).strip();
            shared.append("<p>\uD83D\uDCCE ").append(url.startsWith("https://") && url.length() <= 2000
                    ? "<a href=\"" + HtmlRichText.escape(url) + "\">" + HtmlRichText.escape(name) + "</a>" : HtmlRichText.escape(name)).append("</p>");
        }
        // A shared file stays in the sender's OneDrive: the Case shows its name and a link, never a copy.
        if (!shared.isEmpty()) {
            String words = html.isBlank() ? "<p>" + HtmlRichText.escape(event.path("text").asText("").strip()).replace("\n", "<br>") + "</p>" : html;
            html = (words.equals("<p></p>") ? "" : words) + shared;
        }
        Instant at = Instant.parse(event.path("at").asText());
        var payload = json.createObjectNode().put("kind", kind).put("chat", chat).put("messageId", messageId)
                .put("from", event.path("from").asText("")).put("fromName", clean(event.path("fromName").asText("")))
                .put("at", at.toString());
        if (!"delete".equals(kind)) {
            payload.put("text", text);
            if (!html.isBlank() && html.length() <= 200_000) {
                payload.put("html", html);
                if (event.path("attachments").asInt(0) > 0) payload.put("note", ATTACHMENT_NOTE);
                if (event.path("mentions").isObject()) payload.set("mentions", event.get("mentions").deepCopy());
            }
            var images = payload.putArray("images");
            for (JsonNode image : event.path("images")) {
                String ref = image.path("ref").asText("");
                if (images.size() < MAX_IMAGES && ref.startsWith("https://") && ref.length() <= 255) {
                    images.addObject().put("ref", ref).put("name", clean(image.path("name").asText("")));
                }
            }
        }
        String key = "new".equals(kind) ? createKey(chat, messageId) : kind + ":" + messageId + ":" + at.toEpochMilli() + ":" + hash(chat);
        tx.executeWithoutResult(status -> {
            if (!accounts.approved(account.integrationId(), chat)) return;
            events.persistAuthenticated(PROVIDER, account.integrationId(), key, payload.toString(), UUID.randomUUID().toString());
            health.providerEventReceived(account.integrationId(), Instant.now());
        });
    }

    /** Reactions arrive as the whole current state of one message; an unchanged state is not stored. */
    private void acceptReactions(Account account, String chat, String messageId, JsonNode event) {
        var rows = json.createArrayNode();
        for (JsonNode row : event.path("reactions")) {
            String user = row.path("user").asText("");
            String emoji = row.path("emoji").asText("");
            if (!user.isEmpty() && user.length() <= 255 && !emoji.isBlank() && emoji.length() <= 64 && rows.size() < 200) {
                rows.addObject().put("user", user).put("name", clean(row.path("name").asText(""))).put("emoji", emoji)
                        .put("self", row.path("self").asBoolean());
            }
        }
        var payload = json.createObjectNode().put("kind", "reactions").put("chat", chat).put("messageId", messageId);
        payload.set("reactions", rows);
        String key = "reactions:" + messageId + ":" + UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            if (!accounts.approved(account.integrationId(), chat)
                    || !accounts.messageExpected(account.integrationId(), chat, messageId, createKey(chat, messageId))
                    || !reactions.differs(account.integrationId(), chat, messageId, reactions(rows))) return;
            events.persistAuthenticated(PROVIDER, account.integrationId(), key, payload.toString(), UUID.randomUUID().toString());
            health.providerEventReceived(account.integrationId(), Instant.now());
        });
    }

    private static List<Reaction> reactions(JsonNode rows) {
        var result = new ArrayList<Reaction>();
        rows.forEach(row -> result.add(new Reaction(row.path("user").asText(),
                row.path("name").asText("").isEmpty() ? null : row.path("name").asText(), row.path("emoji").asText(), row.path("self").asBoolean())));
        return result;
    }

    /** Processes every due event once; visible for tests. */
    int drain() {
        List<InboundEvent> due = tx.execute(status -> events.reserveDueForDispatch(PROVIDER, 50));
        if (due == null) return 0;
        for (InboundEvent event : due) {
            try {
                process(event.id());
            } catch (RuntimeException failure) {
                int attempts = events.findById(event.id()).map(InboundEvent::attempts).orElse(MAX_ATTEMPTS);
                if (attempts >= MAX_ATTEMPTS) {
                    events.moveToDlq(event.id(), "TRANSIENT", "TEAMS_PERSONAL_PROCESSING_FAILED");
                } else {
                    events.scheduleRetry(event.id(), "TEAMS_PERSONAL_PROCESSING_FAILED",
                            Duration.ofSeconds(Math.min(1800, 15L << Math.min(attempts, 7))));
                }
            }
        }
        return due.size();
    }

    private void process(UUID eventId) {
        processor.process(eventId, "TEAMS_PERSONAL_PROCESSING_FAILED", inbound -> {
            if (!PROVIDER.equals(inbound.provider())) return;
            JsonNode event = json.readTree(inbound.payloadJson());
            String chat = event.path("chat").asText("");
            String messageId = event.path("messageId").asText("");
            String from = event.path("from").asText("");
            String text = event.path("text").asText("");
            if ("reactions".equals(event.path("kind").asText(""))) {
                if (accounts.approved(inbound.integrationId(), chat)) {
                    reactions.replace(inbound.integrationId(), chat, messageId, reactions(event.path("reactions")), inbound.correlationId());
                }
                return;
            }
            Mutation mutation = switch (event.path("kind").asText("")) {
                case "new" -> Mutation.CREATE;
                case "edit" -> Mutation.EDIT;
                case "delete" -> Mutation.DELETE;
                default -> null;
            };
            if (mutation == null || from.isEmpty() || (mutation != Mutation.DELETE && text.isBlank() && event.path("images").isEmpty())
                    || (mutation != Mutation.CREATE && !accounts.messageExpected(inbound.integrationId(), chat, messageId, createKey(chat, messageId)))) {
                outcomes.mark(inbound.id(), UNSUPPORTED_PROVIDER_EVENT);
                return;
            }
            ChannelIngestionPolicy.Decision channel = channels.resolve(inbound.integrationId(), chat).orElse(null);
            if (channel == null) {
                outcomes.mark(inbound.id(), UNMAPPED_CHANNEL);
                return;
            }
            if (channel.ignoredForInbound()) {
                outcomes.markIgnoredByChannel(inbound.id());
                return;
            }
            if (!channel.active() || !channel.monitored()) {
                outcomes.mark(inbound.id(), channel.active() ? UNMAPPED_CHANNEL : INACTIVE_CHANNEL);
                return;
            }
            InboundMessageCommandHandler handler = handlers.getIfUnique();
            if (handler == null) throw new IllegalStateException("Inbound message handler is unavailable.");
            String name = event.path("fromName").asText("");
            if (name.isEmpty()) name = accounts.knownAuthor(inbound.integrationId(), from).orElse("Teams user");
            var body = body(event, text);
            var stored = handler.handle(new InboundMessageCommandHandler.Command(inbound.id(), inbound.integrationId(), channel.channelId(),
                    IntegrationProvider.TEAMS_PERSONAL, inbound.externalEventId(), chat, messageId, null, from,
                    mutation == Mutation.DELETE ? null : body.text(), mutation, Instant.parse(event.path("at").asText()),
                    inbound.correlationId(), name, body.format()));
            if (stored == null || stored.messageId() == null) return;
            for (JsonNode image : event.path("images")) {
                String ref = image.path("ref").asText();
                accounts.queueImage(UUID.nameUUIDFromBytes((stored.messageId() + ":teams-personal:" + ref).getBytes(StandardCharsets.UTF_8)),
                        stored.messageId(), stored.caseId(), TeamsPersonalImages.fileName(image.path("name").asText(""), "png"), ref);
            }
        });
    }

    /** The bridge passes Teams' own HTML; the plain text is kept for events stored before that. */
    private static RichText.Body body(JsonNode event, String text) {
        String html = event.path("html").asText("");
        if (html.isEmpty()) return new RichText.Body(text, MessageBodyFormat.PLAIN_TEXT);
        RichText formatted = HtmlRichText.parse(html, id -> null, id -> event.path("mentions").path(id).asText(null));
        String note = event.path("note").asText("");
        if (note.isEmpty()) return formatted.body();
        String separator = formatted.text().isEmpty() ? "" : "\n";
        return new RichText(formatted.text() + separator + note, formatted.spans()).body();
    }

    static boolean chatId(String id) {
        return id.length() <= 255 && id.matches("(19|8):[!-~]+");
    }

    private static String createKey(String chat, String messageId) {
        return "new:" + messageId + ":" + hash(chat);
    }

    private static String clean(String value) {
        String name = value.replaceAll("\\p{Cntrl}", " ").strip();
        return name.length() > 160 ? name.substring(0, 160) : name;
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
