package com.unifiedsupportinbox.provider.email.internal;

import jakarta.mail.Address;
import jakarta.mail.BodyPart;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeUtility;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalizes one RFC 5322 message into the provider-neutral fields the channel needs. Bodies are reduced
 * to plain text (HTML is never rendered or stored), attachments are listed by MIME section only and their
 * bytes are fetched later into quarantine. Nothing here performs network I/O beyond what the caller's
 * already-open IMAP message lazily loads.
 */
final class EmailParser {

    static final int MAX_BODY_CHARS = 20_000;
    static final int MAX_ATTACHMENTS = 20;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_KEY = 200;
    private static final Pattern MESSAGE_ID = Pattern.compile("<([^<>\\s]{1,998})>");
    private static final Pattern QUOTE_HEADER = Pattern.compile(
            "(?im)^(?:On .{1,300}wrote:|W dniu .{1,300}pisze:|Dnia .{1,300}napisał(?:a|\\(a\\))?:|"
                    + "-{2,}\\s*(?:Original Message|Oryginalna wiadomość|Wiadomość oryginalna)\\s*-{2,}|_{20,})\\s*$");

    record AttachmentPart(String partPath, String filename, String contentType, long sizeBytes) {}

    record ParsedEmail(String messageKey, List<String> referenceKeys, String senderAddress, String senderName,
            String subject, Instant sentAt, String text, boolean automated, List<AttachmentPart> attachments) {}

    private EmailParser() {
    }

    static ParsedEmail parse(Message message, String fallbackKey, String mailboxAddress)
            throws MessagingException, IOException {
        String messageKey = messageKeys(header(message, "Message-ID")).stream().findFirst().orElse(fallbackKey);
        LinkedHashSet<String> references = new LinkedHashSet<>();
        references.addAll(messageKeys(header(message, "In-Reply-To")));
        List<String> chain = messageKeys(header(message, "References"));
        for (int index = chain.size() - 1; index >= 0; index--) references.add(chain.get(index));
        references.remove(messageKey);

        InternetAddress sender = sender(message);
        String senderAddress = sender == null ? null : EmailAddresses.normalize(sender.getAddress());
        String senderName = sender == null ? null : clean(sender.getPersonal(), 160);
        String subject = clean(decode(header(message, "Subject")), 500);
        Instant sentAt = message.getSentDate() == null ? null : message.getSentDate().toInstant();

        Body body = new Body();
        walk(message, "", 0, body);
        String text = body.plain != null ? body.plain : body.html != null ? htmlToText(body.html) : "";
        text = normalizeText(text);
        if (!references.isEmpty()) text = withoutQuotedHistory(text);
        if (text.length() > MAX_BODY_CHARS) text = text.substring(0, MAX_BODY_CHARS).stripTrailing() + "\n…";

        boolean automated = automated(message, senderAddress, mailboxAddress);
        return new ParsedEmail(messageKey, List.copyOf(references), senderAddress, senderName, subject, sentAt, text,
                automated, List.copyOf(body.attachments));
    }

    /** Finds the part at an IMAP-style section path ("1", "2.1") using the same walk as {@link #parse}. */
    static Optional<Part> partAt(Message message, String path) throws MessagingException, IOException {
        Part current = message;
        for (String segment : path.split("\\.")) {
            Object content = current.getContent();
            int index = Integer.parseInt(segment) - 1;
            if (content instanceof Multipart multipart) {
                if (index < 0 || index >= multipart.getCount()) return Optional.empty();
                current = multipart.getBodyPart(index);
            } else if (index == 0 && current == message) {
                return Optional.of(current);
            } else {
                return Optional.empty();
            }
        }
        return Optional.of(current);
    }

    /** Normalizes a header value holding one or more Message-IDs into stable index keys. */
    static List<String> messageKeys(String value) {
        if (value == null || value.isBlank()) return List.of();
        List<String> keys = new ArrayList<>();
        Matcher matcher = MESSAGE_ID.matcher(value);
        while (matcher.find() && keys.size() < 50) keys.add(key(matcher.group(1)));
        if (keys.isEmpty()) {
            String bare = value.strip();
            if (!bare.isEmpty() && !bare.contains(" ") && bare.length() <= 998) keys.add(key(bare));
        }
        return keys;
    }

    static String key(String messageId) {
        String normalized = messageId.strip();
        if (normalized.length() <= MAX_KEY && normalized.codePoints().noneMatch(Character::isISOControl)) {
            return normalized;
        }
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void walk(Part part, String path, int depth, Body body) throws MessagingException, IOException {
        if (depth > MAX_DEPTH) return;
        if (part.isMimeType("multipart/*") && part.getContent() instanceof Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                BodyPart child = multipart.getBodyPart(index);
                walk(child, path.isEmpty() ? Integer.toString(index + 1) : path + "." + (index + 1), depth + 1, body);
            }
            return;
        }
        String section = path.isEmpty() ? "1" : path;
        String filename = filename(part);
        boolean attachment = Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())
                || filename != null && !part.isMimeType("text/plain") && !part.isMimeType("text/html")
                || part.isMimeType("message/rfc822");
        if (!attachment && part.isMimeType("text/plain") && body.plain == null) {
            body.plain = readText(part);
        } else if (!attachment && part.isMimeType("text/html") && body.html == null) {
            body.html = readText(part);
        } else if (attachment || filename != null) {
            if (body.attachments.size() < MAX_ATTACHMENTS) {
                String type = contentType(part);
                String name = filename != null ? filename : "message/rfc822".equals(type) ? "message.eml" : "attachment";
                body.attachments.add(new AttachmentPart(section, name, type, Math.max(part.getSize(), 0)));
            }
        }
    }

    private static String readText(Part part) throws MessagingException, IOException {
        Object content = part.getContent();
        if (content instanceof String text) return text.length() > 4 * MAX_BODY_CHARS ? text.substring(0, 4 * MAX_BODY_CHARS) : text;
        if (content instanceof InputStream stream) {
            try (stream) {
                byte[] bytes = stream.readNBytes(4 * MAX_BODY_CHARS);
                return new String(bytes, StandardCharsets.UTF_8);
            }
        }
        return "";
    }

    private static boolean automated(Message message, String senderAddress, String mailboxAddress)
            throws MessagingException {
        String autoSubmitted = header(message, "Auto-Submitted");
        if (autoSubmitted != null && !"no".equalsIgnoreCase(autoSubmitted.strip())) return true;
        String precedence = header(message, "Precedence");
        if (precedence != null && precedence.strip().toLowerCase(Locale.ROOT).matches("bulk|junk|auto_reply")) return true;
        if (header(message, "X-Autoreply") != null || header(message, "X-Autorespond") != null) return true;
        if (message.isMimeType("multipart/report")) return true;
        String returnPath = header(message, "Return-Path");
        if (returnPath != null && returnPath.strip().equals("<>")) return true;
        if (senderAddress == null) return true;
        String local = senderAddress.substring(0, senderAddress.indexOf('@'));
        if (local.equals("mailer-daemon") || local.equals("postmaster")) return true;
        // Copies of the mailbox's own replies (or loops through it) are never customer messages.
        return senderAddress.equals(mailboxAddress);
    }

    private static InternetAddress sender(Message message) throws MessagingException {
        Address[] from;
        try {
            from = message.getFrom();
        } catch (MessagingException malformed) {
            return null;
        }
        if (from == null) return null;
        for (Address address : from) {
            if (address instanceof InternetAddress internet && EmailAddresses.valid(internet.getAddress())) return internet;
        }
        return null;
    }

    private static String filename(Part part) {
        try {
            String name = part.getFileName();
            return name == null ? null : clean(decode(name), 255);
        } catch (MessagingException malformed) {
            return "attachment";
        }
    }

    private static String contentType(Part part) {
        try {
            return new ContentType(part.getContentType()).getBaseType().toLowerCase(Locale.ROOT);
        } catch (MessagingException | RuntimeException malformed) {
            return "application/octet-stream";
        }
    }

    private static String header(Part part, String name) throws MessagingException {
        String[] values = part.getHeader(name);
        return values == null || values.length == 0 ? null : values[0];
    }

    private static String decode(String value) {
        if (value == null) return null;
        try {
            return MimeUtility.decodeText(MimeUtility.unfold(value));
        } catch (IOException malformed) {
            return value;
        }
    }

    static String clean(String value, int max) {
        if (value == null) return null;
        String cleaned = value.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").strip();
        if (cleaned.isEmpty()) return null;
        return cleaned.length() > max ? cleaned.substring(0, max) : cleaned;
    }

    static String normalizeText(String text) {
        String unified = text.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "")
                .replaceAll("[ \\t]+\\n", "\n")
                .replaceAll("\\n{3,}", "\n\n");
        return unified.strip();
    }

    /** Keeps the new part of a reply: drops the quoted history clients append below a reply header. */
    static String withoutQuotedHistory(String text) {
        Matcher header = QUOTE_HEADER.matcher(text);
        String head = header.find() ? text.substring(0, header.start()) : text;
        List<String> kept = new ArrayList<>();
        for (String line : head.split("\n", -1)) kept.add(line);
        while (!kept.isEmpty() && (kept.getLast().isBlank() || kept.getLast().startsWith(">"))) kept.removeLast();
        String result = String.join("\n", kept).strip();
        return result.isEmpty() ? text : result;
    }

    /** Minimal, non-rendering HTML to text conversion: markup is dropped, never interpreted. */
    static String htmlToText(String html) {
        String text = html
                .replaceAll("(?is)<(script|style|head|title)[^>]*>.*?</\\1\\s*>", " ")
                .replaceAll("(?is)<!--.*?-->", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|tr|h[1-6]|li|blockquote|table)\\s*>", "\n")
                .replaceAll("(?i)<li[^>]*>", "• ")
                .replaceAll("(?s)<[^>]*>", "");
        return unescape(text).replace(' ', ' ');
    }

    private static String unescape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        Matcher entity = Pattern.compile("&(#x?[0-9a-fA-F]{1,6}|amp|lt|gt|quot|apos|nbsp);").matcher(text);
        int last = 0;
        while (entity.find()) {
            out.append(text, last, entity.start());
            String name = entity.group(1);
            String replacement = switch (name) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> " ";
                default -> {
                    try {
                        int codePoint = name.startsWith("#x") || name.startsWith("#X")
                                ? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1));
                        yield Character.isValidCodePoint(codePoint) && !Character.isISOControl(codePoint)
                                ? new String(Character.toChars(codePoint)) : "";
                    } catch (NumberFormatException malformed) {
                        yield "";
                    }
                }
            };
            out.append(replacement);
            last = entity.end();
        }
        return out.append(text.substring(last)).toString();
    }

    private static final class Body {
        String plain;
        String html;
        final List<AttachmentPart> attachments = new ArrayList<>();
    }
}
