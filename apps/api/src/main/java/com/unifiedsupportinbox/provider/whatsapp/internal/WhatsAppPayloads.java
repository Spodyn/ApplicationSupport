package com.unifiedsupportinbox.provider.whatsapp.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Pure normalization of a WhatsApp Cloud API webhook (object "whatsapp_business_account"). Only customer messages
 * become Case messages: delivery statuses, reactions and system notices are acknowledged and dropped. Media is not
 * imported (DEC-WHATSAPP-CHANNEL-001): it is shown as a labelled placeholder with its caption.
 */
final class WhatsAppPayloads {

    static final int MAX_BODY = 20_000;

    private WhatsAppPayloads() {
    }

    record Incoming(String phoneNumberId, String waId, String profileName, String messageId, Instant sentAt,
            String body, String contextMessageId) {}

    static List<Incoming> messages(JsonNode root) {
        List<Incoming> result = new ArrayList<>();
        if (root == null || !"whatsapp_business_account".equals(root.path("object").asText(null))) return result;
        for (JsonNode entry : root.path("entry")) {
            for (JsonNode change : entry.path("changes")) {
                if (!"messages".equals(change.path("field").asText(null))) continue;
                JsonNode value = change.path("value");
                String phoneNumberId = value.path("metadata").path("phone_number_id").asText(null);
                if (phoneNumberId == null || !phoneNumberId.matches("[0-9]{5,32}")) continue;
                Map<String, String> names = new HashMap<>();
                for (JsonNode contact : value.path("contacts")) {
                    String waId = contact.path("wa_id").asText(null);
                    String name = contact.path("profile").path("name").asText(null);
                    if (waId != null && name != null && !name.isBlank()) names.put(waId, clean(name, 200));
                }
                for (JsonNode message : value.path("messages")) {
                    Incoming incoming = message(phoneNumberId, message, names);
                    if (incoming != null) result.add(incoming);
                }
            }
        }
        return result;
    }

    private static Incoming message(String phoneNumberId, JsonNode message, Map<String, String> names) {
        String from = message.path("from").asText(null);
        String id = message.path("id").asText(null);
        if (from == null || !from.matches("[0-9]{5,20}") || id == null || id.isBlank() || id.length() > 255) return null;
        String body = body(message);
        if (body == null || body.isBlank()) return null;
        Instant sentAt;
        try {
            sentAt = Instant.ofEpochSecond(Long.parseLong(message.path("timestamp").asText("")));
        } catch (NumberFormatException missing) {
            sentAt = Instant.now();
        }
        String context = message.path("context").path("id").asText(null);
        return new Incoming(phoneNumberId, from, names.get(from), id, sentAt, clean(body, MAX_BODY),
                context == null || context.length() > 255 ? null : context);
    }

    /** The text a person sees in WhatsApp, or {@code null} for events that are not a customer message. */
    static String body(JsonNode message) {
        String type = message.path("type").asText("");
        return switch (type) {
            case "text" -> message.path("text").path("body").asText(null);
            case "image" -> placeholder("Image", message.path("image").path("caption").asText(null));
            case "video" -> placeholder("Video", message.path("video").path("caption").asText(null));
            case "audio" -> placeholder(message.path("audio").path("voice").asBoolean(false) ? "Voice message" : "Audio", null);
            case "document" -> placeholder("Document" + name(message.path("document").path("filename").asText(null)),
                    message.path("document").path("caption").asText(null));
            case "sticker" -> placeholder("Sticker", null);
            case "location" -> placeholder("Location" + name(message.path("location").path("name").asText(null)),
                    message.path("location").path("address").asText(null));
            case "contacts" -> placeholder("Contact card", null);
            case "button" -> message.path("button").path("text").asText(null);
            case "interactive" -> {
                JsonNode interactive = message.path("interactive");
                String title = interactive.path("button_reply").path("title").asText(null);
                yield title != null ? title : interactive.path("list_reply").path("title").asText(null);
            }
            case "unsupported" -> placeholder("Unsupported message", null);
            default -> null; // reaction, system, order, request_welcome: no Case message
        };
    }

    private static String placeholder(String label, String caption) {
        String marker = "[" + label + " — attachments are not imported from WhatsApp]";
        return caption == null || caption.isBlank() ? marker : marker + "\n" + caption;
    }

    private static String name(String value) {
        return value == null || value.isBlank() ? "" : ": " + clean(value, 120);
    }

    static String clean(String value, int max) {
        StringBuilder text = new StringBuilder();
        value.codePoints().filter(cp -> cp == '\n' || cp == '\t' || !Character.isISOControl(cp)).forEach(text::appendCodePoint);
        String cleaned = text.toString().strip();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }
}
