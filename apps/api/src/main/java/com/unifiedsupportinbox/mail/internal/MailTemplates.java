package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.internal.MailTransport.OutgoingMail;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Fixed templates, in English for now. Every variable is HTML-escaped and stripped of control characters;
 * notification e-mail carries metadata only (DEC-SYSTEM-MAIL-001, contract section 14): never a
 * customer message body or attachment. Layout uses tables and inline styles, which every mail program shows alike,
 * and no remote pictures: the logo and its animated line travel inside the message,
 * so nothing is blocked or tracked. Colours are those of the dark application theme (design/tokens.json).
 */
final class MailTemplates {

    static final String ACCOUNT_RESET = "PASSWORD_RESET";
    static final String INVITATION = "INVITATION";
    static final String COMPANY_DELETION = "COMPANY_DELETION";
    static final String NOTIFICATION = "NOTIFICATION";
    static final String TEST = "TEST";
    static final String WEEKLY_REPORT = "WEEKLY_REPORT";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm 'UTC'", Locale.ENGLISH)
            .withZone(ZoneId.of("UTC"));

    /** Content ids of the pictures that {@link SmtpMailTransport} puts into the message, and their files. */
    static final Map<String, String> PICTURES = Map.of("hdinbox-logo", "mail/logo.png", "hdinbox-route", "mail/route.gif");

    private static final String BACKGROUND = "#0B1020";
    private static final String CARD = "#131A30";
    private static final String FIELD = "#10162B";
    private static final String LINE = "#2A3352";
    private static final String INK = "#E7E9F2";
    private static final String MUTED = "#98A1B7";
    private static final String ACCENT = "#6D4AFF";
    private static final String LINK = "#B3A3FF";
    private static final String RED = "#FF928A";
    private static final String AMBER = "#FFC46B";

    /** What one Case is about; every part but the reference may be missing. */
    record CaseFacts(String reference, String customer, String owner, Instant replyDue) { }

    private record Event(String label, String explanation, String colour) { }

    private static final Map<String, Event> EVENTS = Map.of(
            "sla_breached", new Event("SLA breached", "The agreed time for this Case has passed.", RED),
            "sla_warning", new Event("SLA warning", "The agreed time for this Case ends soon.", AMBER),
            "unclaimed_too_long", new Event("Case unclaimed too long", "Nobody has claimed this Case yet.", AMBER),
            "in_progress_too_long", new Event("Case in progress too long", "This Case has been open longer than your team allows.", AMBER),
            "integration_disconnected", new Event("Integration disconnected",
                    "New messages from this service may not arrive until it is connected again.", RED));

    private MailTemplates() {
    }

    static OutgoingMail passwordReset(String recipient, String organization, String name, String link, Instant expiresAt) {
        return new Message("Reset your HDInbox password", "The link works once and expires in 5 minutes.", organization, name)
                .title("Reset your password")
                .row("Account", account(name, recipient))
                .row("Company", organization)
                .row("Link expires", TIME.format(expiresAt))
                .row("Also needed", "Your sign-in code, if you use one")
                .button("Choose a new password", link)
                .build(recipient, "You did not ask for this? Your password has not changed, and you can delete this e-mail.");
    }

    static OutgoingMail invitation(String recipient, String organization, String name, String link, Instant expiresAt) {
        return new Message(clean(organization) + " invited you to HDInbox", "Set a password to open your account.", organization, name)
                .title("Join " + clean(organization) + " on HDInbox")
                .paragraph("Your team answers customers from Slack, Microsoft Teams, Telegram and other channels in one shared inbox."
                        + " Your account is ready and only needs a password.")
                .row("Account", account(name, recipient))
                .row("Company", organization)
                .row("Link expires", TIME.format(expiresAt))
                .button("Set your password", link)
                .build(recipient, "The link works once. If it has expired, ask your administrator for a new one."
                        + " If you do not know this company, you can delete this e-mail.");
    }

    static OutgoingMail companyDeletion(String recipient, String organization, String company, String code, Instant expiresAt) {
        return new Message("Confirm deleting " + clean(company), "Your code is valid for 5 minutes.", organization, null)
                .title("Delete " + clean(company) + "?")
                .code(code)
                .row("Company", company)
                .row("Code expires", TIME.format(expiresAt))
                .row("Will be deleted", "Conversations, files, accounts and backups")
                .row("Can be undone", "No", RED)
                .build(recipient, "You did not ask for this? Do not share the code, and change your superadmin password now.");
    }

    static OutgoingMail notification(String recipient, String organization, String eventType,
            String severity, CaseFacts facts, String link) {
        Event event = EVENTS.getOrDefault(eventType, new Event(clean(eventType), "", INK));
        String subject = "[" + clean(organization) + "] " + event.label() + (facts == null ? "" : ": " + facts.reference());
        Message message = new Message(subject, event.explanation(), organization, null)
                .title(facts == null || facts.customer() == null ? event.label() : facts.customer());
        if (!event.explanation().isEmpty()) message.paragraph(event.explanation());
        message.row("Status", event.label(), event.colour());
        if (facts != null) {
            message.row("Case", facts.reference());
            if (facts.replyDue() != null) message.row("First reply due", TIME.format(facts.replyDue()));
            message.row("Claimed by", facts.owner() == null ? "Nobody yet" : facts.owner());
        }
        if (severity != null) message.row("Severity", capitalized(severity));
        if ("integration_disconnected".equals(eventType)) message.row("What to do", "Connect it again in Settings, Integrations");
        if (link != null) message.button(facts != null ? "Open the Case"
                : "integration_disconnected".equals(eventType) ? "Open Integrations" : "Open HDInbox", link);
        return message.build(recipient, "You get this e-mail because of a notification rule in HDInbox. Customer messages are never sent by e-mail.");
    }

    /** DEC-WEEKLY-REPORT-001: the previous week's figures; counts, durations, channel names and Case references only. */
    static OutgoingMail weeklyReport(String recipient, String organization, JsonNode report, String baseUrl) {
        JsonNode median = report.get("medianFirstResponseSeconds");
        long due = number(report, "slaDue");
        String days = days(text(report, "from"), text(report, "to"));
        Message message = new Message("[" + clean(organization) + "] Weekly report " + text(report, "week"),
                number(report, "created") + " new, " + number(report, "resolved") + " resolved, " + number(report, "open") + " still open",
                organization, null)
                .title("Your week, " + days)
                .row("New Cases", Long.toString(number(report, "created")))
                .row("Resolved", Long.toString(number(report, "resolved")))
                .row("Still open", Long.toString(number(report, "open")))
                .row("First reply", median == null || median.isNull() ? "No data" : duration(median.asLong()) + " (median)")
                .row("Replies on time", due == 0 ? "No data" : number(report, "slaMet") + " of " + due
                        + " (" + Math.round(100.0 * number(report, "slaMet") / due) + "%)");
        List<String> channels = new ArrayList<>();
        if (report.get("channels") != null) {
            report.get("channels").forEach(item -> channels.add(text(item, "channel") + " (" + provider(text(item, "provider")) + "): "
                    + number(item, "count")));
        }
        if (!channels.isEmpty()) message.row("Busiest channels", String.join("\n", channels));
        List<String> oldest = new ArrayList<>();
        if (report.get("oldestOpen") != null) {
            report.get("oldestOpen").forEach(item -> oldest.add(text(item, "reference") + ", " + text(item, "customer") + ": "
                    + (number(item, "ageDays") == 1 ? "1 day" : number(item, "ageDays") + " days")));
        }
        if (!oldest.isEmpty()) message.row("Waiting longest", String.join("\n", oldest));
        return message.button("Open statistics", baseUrl + "/statistics")
                .build(recipient, "Sent every Monday. Days follow the time zone " + text(report, "timezone")
                        + ". The report contains only figures and Case numbers, never conversation text.");
    }

    static OutgoingMail test(String recipient, String organization) {
        return new Message("HDInbox test e-mail", "Your mail settings work.", organization, null)
                .title("Your mail settings work")
                .row("Company", organization)
                .row("Sent to", recipient)
                .row("Next step", "None. HDInbox can now send password links, invitations and notifications.")
                .build(recipient, "An administrator sent this test from Settings.");
    }

    /** "21 to 27 December 2026", or both full dates when the week crosses a month. */
    private static String days(String from, String to) {
        LocalDate first = LocalDate.parse(from);
        LocalDate last = LocalDate.parse(to);
        String start = first.getMonth() == last.getMonth() ? Integer.toString(first.getDayOfMonth())
                : DateTimeFormatter.ofPattern(first.getYear() == last.getYear() ? "d MMMM" : "d MMMM yyyy", Locale.ENGLISH).format(first);
        return start + " to " + DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH).format(last);
    }

    private static String account(String name, String recipient) {
        String safe = singleLine(name);
        return safe.isEmpty() ? recipient : safe + "\n" + recipient;
    }

    private static String capitalized(String value) {
        String lower = singleLine(value).toLowerCase(Locale.ROOT);
        return lower.isEmpty() ? lower : Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    /** Up to two letters for the round mark at the end of the line; the address stands in for a missing name. */
    static String initials(String name, String recipient) {
        String safe = singleLine(name);
        String[] words = (safe.isEmpty() ? recipient : safe).split(" ");
        String letters = first(words[0]) + (words.length > 1 ? first(words[words.length - 1]) : "");
        return letters.toUpperCase(Locale.ROOT);
    }

    private static String first(String word) {
        return word.isEmpty() ? "" : word.substring(0, word.offsetByCodePoints(0, 1));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asString();
    }

    private static long number(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? 0 : value.asLong();
    }

    static String duration(long seconds) {
        if (seconds < 60) return seconds + " s";
        long minutes = Math.round(seconds / 60.0);
        if (minutes < 60) return minutes + " min";
        return (minutes / 60) + " h " + (minutes % 60) + " min";
    }

    private static String provider(String code) {
        return switch (code) {
            case "SLACK" -> "Slack";
            case "TEAMS" -> "Microsoft Teams";
            case "TELEGRAM" -> "Telegram";
            case "EMAIL" -> "E-mail";
            case "WHATSAPP" -> "WhatsApp";
            case "TEAMS_PERSONAL" -> "Teams Free";
            case "DISCORD" -> "Discord";
            default -> code;
        };
    }

    static String singleLine(String value) {
        String cleaned = clean(value);
        return cleaned.replaceAll("\\s+", " ").strip();
    }

    private static String clean(String value) {
        // Drop control characters except newline/tab so no variable can inject headers or markup.
        return value == null ? "" : value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
    }

    private static String escape(String value) {
        StringBuilder escaped = new StringBuilder();
        for (char character : clean(value).toCharArray()) {
            switch (character) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&#39;");
                default -> escaped.append(character);
            }
        }
        return escaped.toString();
    }

    /** Builds the HTML and the plain-text version together, so neither can miss a part. */
    private static final class Message {
        private static final String TABLE = "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\"";
        private static final Pattern ADDRESS = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");
        private static final String CELL = "border-top:1px solid " + LINE + ";line-height:22px;";
        private final String subject;
        private final String preview;
        private final String organization;
        private final String name;
        private final StringBuilder above = new StringBuilder();
        private final StringBuilder rows = new StringBuilder();
        private final StringBuilder text = new StringBuilder();
        private String title = "";
        private String action = "";
        private String link;

        Message(String subject, String preview, String organization, String name) {
            this.subject = subject;
            this.preview = preview;
            this.organization = organization;
            this.name = name;
        }

        Message title(String value) {
            title = singleLine(value);
            text.append(title).append("\n\n");
            return this;
        }

        Message paragraph(String value) {
            above.append("<p style=\"margin:0 0 24px;font-size:16px;line-height:26px;color:" + INK + "\">").append(escape(value)).append("</p>");
            text.append(clean(value)).append("\n\n");
            return this;
        }

        Message code(String value) {
            above.append("<p style=\"margin:0 0 24px;padding:22px 0;border:1px solid " + LINE + ";border-radius:7px;background:" + FIELD
                    + ";text-align:center;font-family:Consolas,Menlo,monospace;font-size:36px;line-height:42px;font-weight:700;letter-spacing:8px;color:#FFFFFF\">")
                    .append(escape(value)).append("</p>");
            text.append("Code: ").append(clean(value)).append("\n\n");
            return this;
        }

        Message row(String label, String value) {
            return row(label, value, INK);
        }

        /** One line of the list; a new line in the value stays a new line. */
        Message row(String label, String value, String colour) {
            rows.append("<tr><td width=\"128\" valign=\"top\" style=\"" + CELL + "padding:15px 16px 15px 0;font-size:14px;color:" + MUTED + "\">")
                    .append(escape(label)).append("</td><td valign=\"top\" style=\"" + CELL + "padding:15px 0;font-size:16px;word-break:break-word;color:")
                    .append(colour).append(colour.equals(INK) ? "" : ";font-weight:600").append("\">")
                    .append(addresses(escape(value), colour).replace("\n", "<br>")).append("</td></tr>");
            text.append(clean(label)).append(": ").append(clean(value).replace("\n", ", ")).append('\n');
            return this;
        }

        /** Mail programs turn a bare address into a dark blue link, unreadable here; a link of our own keeps its colour. */
        private static String addresses(String escaped, String colour) {
            return ADDRESS.matcher(escaped).replaceAll(found -> Matcher.quoteReplacement("<a href=\"mailto:" + found.group()
                    + "\" style=\"color:" + colour + ";text-decoration:none\">" + found.group() + "</a>"));
        }

        Message button(String label, String link) {
            this.link = link;
            action = TABLE + " style=\"margin:28px 0 0\"><tr><td align=\"center\" bgcolor=\"" + ACCENT + "\" style=\"border-radius:7px;background:" + ACCENT
                    + "\"><a href=\"" + escape(link) + "\" style=\"display:block;padding:14px 20px;font-size:16px;line-height:20px;font-weight:600;color:#FFFFFF;text-decoration:none\">"
                    + escape(label) + "</a></td></tr></table>";
            text.append('\n').append(clean(label)).append(":\n").append(link).append('\n');
            return this;
        }

        OutgoingMail build(String recipient, String reason) {
            String automatic = "Automatic message from HDInbox for " + singleLine(organization) + ". Please do not reply.";
            String address = link == null ? "" : "<br><br>Button not working? Open this address:<br><a href=\"" + escape(link)
                    + "\" style=\"color:" + LINK + ";word-break:break-all;text-decoration:none\">" + escape(link) + "</a>";
            String page = """
                    <!DOCTYPE html>
                    <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                    <meta name="color-scheme" content="dark"><meta name="supported-color-schemes" content="dark"><title>{subject}</title></head>
                    <body bgcolor="{background}" style="margin:0;padding:0;background:{background};font-family:Inter,'Segoe UI',Helvetica,Arial,sans-serif">
                    <div style="display:none;max-height:0;overflow:hidden;opacity:0">{preview}</div>
                    {table} bgcolor="{background}" style="background:{background}"><tr><td align="center" style="padding:32px 24px 30px">
                    {table} style="max-width:560px"><tr>
                    <td width="48"><img src="cid:hdinbox-logo" width="48" height="48" alt="HDInbox" style="display:block;border:0"></td>
                    <td style="padding:0 6px"><img src="cid:hdinbox-route" width="420" alt="" style="display:block;width:100%;height:auto;border:0"></td>
                    <td width="44"><table role="presentation" cellpadding="0" cellspacing="0"><tr><td width="44" height="44" align="center" style="width:44px;height:44px;border-radius:22px;background:#1B1742;font-size:15px;font-weight:600;color:#D6CDFF">{initials}</td></tr></table></td>
                    </tr><tr><td colspan="3" style="padding:44px 0 0"><h1 style="margin:0;font-size:34px;line-height:40px;font-weight:700;letter-spacing:-.8px;color:#FFFFFF">{title}</h1></td></tr></table>
                    </td></tr><tr><td align="center" bgcolor="{card}" style="background:{card};padding:30px 24px 40px">
                    {table} style="max-width:560px"><tr><td>{above}{table} style="border-bottom:1px solid {line}">{rows}</table>{action}</td></tr>
                    <tr><td style="padding:32px 0 0;font-size:13px;line-height:21px;color:{muted}">{reason}{address}<br><br>{automatic}</td></tr></table>
                    </td></tr></table></body></html>
                    """;
            // The fixed parts go first, so a variable that looks like a placeholder is never filled in.
            page = page.replace("{table}", TABLE).replace("{background}", BACKGROUND).replace("{card}", CARD).replace("{line}", LINE).replace("{muted}", MUTED);
            page = fill(page, Map.of("subject", escape(singleLine(subject)), "preview", escape(preview), "initials", escape(initials(name, recipient)),
                    "title", escape(title), "above", above.toString(), "rows", rows.toString(), "action", action,
                    "reason", escape(reason), "address", address, "automatic", escape(automatic)));
            String plain = text.toString().strip() + "\n\n" + reason + "\n\n-- \n" + automatic + "\n";
            return new OutgoingMail(recipient, singleLine(subject), plain, page);
        }

        private static String fill(String page, Map<String, String> values) {
            return Pattern.compile("\\{([a-z]+)}").matcher(page)
                    .replaceAll(found -> Matcher.quoteReplacement(values.getOrDefault(found.group(1), found.group())));
        }
    }
}
