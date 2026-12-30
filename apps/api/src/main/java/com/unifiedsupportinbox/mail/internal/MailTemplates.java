package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailLocale;
import com.unifiedsupportinbox.mail.internal.MailTransport.OutgoingMail;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Fixed PL/EN templates. Every variable is HTML-escaped and stripped of control characters;
 * notification e-mail carries metadata only (DEC-SYSTEM-MAIL-001, contract section 14): never a
 * customer message body or attachment.
 */
final class MailTemplates {

    static final String ACCOUNT_RESET = "PASSWORD_RESET";
    static final String INVITATION = "INVITATION";
    static final String COMPANY_DELETION = "COMPANY_DELETION";
    static final String NOTIFICATION = "NOTIFICATION";
    static final String TEST = "TEST";
    static final String WEEKLY_REPORT = "WEEKLY_REPORT";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
            .withZone(ZoneId.of("UTC"));

    private static final Map<String, String[]> EVENTS = Map.of(
            "sla_breached", new String[] {"Przekroczone SLA", "SLA breached"},
            "sla_warning", new String[] {"Ostrzeżenie SLA", "SLA warning"},
            "unclaimed_too_long", new String[] {"Sprawa nieprzejęta zbyt długo", "Case unclaimed too long"},
            "in_progress_too_long", new String[] {"Sprawa w trakcie zbyt długo", "Case in progress too long"},
            "integration_disconnected", new String[] {"Rozłączona integracja", "Integration disconnected"},
            "weekly_report", new String[] {"Raport tygodniowy", "Weekly report"});

    private MailTemplates() {
    }

    static OutgoingMail passwordReset(String recipient, MailLocale locale, String organization, String name, String link, Instant expiresAt) {
        boolean pl = locale == MailLocale.PL;
        String subject = pl ? "Reset hasła — " + organization : "Password reset — " + organization;
        String intro = pl
                ? "Otrzymaliśmy prośbę o zresetowanie hasła do Twojego konta. Link jest jednorazowy i ważny do " + TIME.format(expiresAt) + "."
                : "We received a request to reset the password for your account. The link can be used once and is valid until " + TIME.format(expiresAt) + ".";
        String ignore = pl
                ? "Jeśli to nie Ty, zignoruj tę wiadomość — Twoje hasło pozostanie bez zmian."
                : "If this was not you, ignore this message — your password stays unchanged.";
        return build(recipient, subject, organization, greeting(pl, name), intro, pl ? "Ustaw nowe hasło" : "Set a new password", link, ignore);
    }

    static OutgoingMail invitation(String recipient, MailLocale locale, String organization, String name, String link, Instant expiresAt) {
        boolean pl = locale == MailLocale.PL;
        String subject = pl ? "Zaproszenie do " + organization : "Invitation to " + organization;
        String intro = pl
                ? "Masz konto w HDInbox. Ustaw hasło, aby się zalogować. Link jest jednorazowy i ważny do " + TIME.format(expiresAt) + "."
                : "An account was created for you in HDInbox. Set a password to sign in. The link can be used once and is valid until " + TIME.format(expiresAt) + ".";
        String ignore = pl
                ? "Jeśli nie spodziewasz się tego zaproszenia, zignoruj tę wiadomość."
                : "If you did not expect this invitation, ignore this message.";
        return build(recipient, subject, organization, greeting(pl, name), intro, pl ? "Ustaw hasło" : "Set password", link, ignore);
    }

    static OutgoingMail companyDeletion(String recipient, MailLocale locale, String organization, String company, String code, Instant expiresAt) {
        boolean pl = locale == MailLocale.PL;
        String subject = pl ? "Kod usunięcia firmy — HDInbox" : "Company deletion code — HDInbox";
        String intro = pl
                ? "Ktoś chce od razu i na stałe usunąć dane firmy " + company + ". Tej operacji nie można cofnąć.\n\nKod: " + code
                        + "\n\nKod działa 5 minut, do " + TIME.format(expiresAt) + "."
                : "Someone wants to permanently delete the data of " + company + " now. This cannot be undone.\n\nCode: " + code
                        + "\n\nThe code works for 5 minutes, until " + TIME.format(expiresAt) + ".";
        String ignore = pl
                ? "Jeśli to nie Ty, nie podawaj nikomu kodu i zmień hasło superadmina."
                : "If this was not you, do not share the code and change the superadmin password.";
        return build(recipient, subject, organization, pl ? "Usunięcie firmy " + company : "Deleting " + company, intro, null, null, ignore);
    }

    static OutgoingMail notification(String recipient, MailLocale locale, String organization, String eventType,
            String severity, String reference, String customer, String link) {
        boolean pl = locale == MailLocale.PL;
        String[] labels = EVENTS.get(eventType);
        String event = labels == null ? eventType : labels[pl ? 0 : 1];
        StringBuilder details = new StringBuilder();
        if (reference != null) details.append(pl ? "Sprawa: " : "Case: ").append(reference).append('\n');
        if (customer != null) details.append(pl ? "Klient: " : "Customer: ").append(customer).append('\n');
        if (severity != null) details.append(pl ? "Priorytet: " : "Severity: ").append(severity).append('\n');
        String subject = "[" + organization + "] " + event + (reference == null ? "" : " — " + reference);
        String footer = pl
                ? "Powiadomienie wysłane automatycznie. Treść rozmowy z klientem jest dostępna tylko w aplikacji."
                : "Automatic notification. The customer conversation is available only in the application.";
        return build(recipient, subject, organization, event, details.toString().strip(),
                link == null ? null : (pl ? "Otwórz w aplikacji" : "Open in the application"), link, footer);
    }

    /** DEC-WEEKLY-REPORT-001: the previous week's figures; counts, durations, channel names and Case references only. */
    static OutgoingMail weeklyReport(String recipient, MailLocale locale, String organization, JsonNode report, String baseUrl) {
        boolean pl = locale == MailLocale.PL;
        String week = text(report, "week");
        StringBuilder body = new StringBuilder();
        body.append(pl ? "Okres: " : "Period: ").append(text(report, "from")).append(" – ").append(text(report, "to"))
                .append(" (").append(text(report, "timezone")).append(")\n\n");
        body.append(pl ? "Nowe sprawy: " : "New cases: ").append(number(report, "created")).append('\n');
        body.append(pl ? "Rozwiązane: " : "Resolved: ").append(number(report, "resolved")).append('\n');
        body.append(pl ? "Otwarte teraz: " : "Open now: ").append(number(report, "open")).append('\n');
        JsonNode median = report.get("medianFirstResponseSeconds");
        body.append(pl ? "Mediana pierwszej odpowiedzi: " : "Median first response: ")
                .append(median == null || median.isNull() ? "—" : duration(median.asLong(), pl)).append('\n');
        long due = number(report, "slaDue");
        body.append(pl ? "SLA pierwszej odpowiedzi dotrzymane: " : "First-response SLA met: ")
                .append(due == 0 ? "—" : Math.round(100.0 * number(report, "slaMet") / due) + "% (" + number(report, "slaMet") + "/" + due + ")")
                .append('\n');
        JsonNode channels = report.get("channels");
        if (channels != null && !channels.isEmpty()) {
            body.append('\n').append(pl ? "Najwięcej spraw — kanały:" : "Busiest channels:").append('\n');
            channels.forEach(item -> body.append("• ").append(text(item, "channel")).append(" (").append(provider(text(item, "provider")))
                    .append("): ").append(number(item, "count")).append('\n'));
        }
        JsonNode oldest = report.get("oldestOpen");
        if (oldest != null && !oldest.isEmpty()) {
            body.append('\n').append(pl ? "Najstarsze otwarte sprawy:" : "Oldest open cases:").append('\n');
            oldest.forEach(item -> body.append("• ").append(text(item, "reference")).append(" — ").append(text(item, "customer"))
                    .append(", ").append(number(item, "ageDays")).append(pl ? " dni" : " days").append('\n'));
        }
        String subject = "[" + organization + "] " + (pl ? "Raport tygodniowy " : "Weekly report ") + week;
        String footer = pl
                ? "Raport wysyłany w każdy poniedziałek. Zawiera tylko liczby i numery spraw — bez treści rozmów."
                : "Sent every Monday. It contains only figures and case numbers — never conversation text.";
        return build(recipient, subject, organization, (pl ? "Raport tygodniowy " : "Weekly report ") + week, body.toString().strip(),
                pl ? "Otwórz statystyki" : "Open statistics", baseUrl + "/statistics", footer);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asString();
    }

    private static long number(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? 0 : value.asLong();
    }

    static String duration(long seconds, boolean pl) {
        if (seconds < 60) return seconds + " s";
        long minutes = Math.round(seconds / 60.0);
        if (minutes < 60) return minutes + " min";
        return (minutes / 60) + (pl ? " godz. " : " h ") + (minutes % 60) + " min";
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

    static OutgoingMail test(String recipient, MailLocale locale, String organization) {
        boolean pl = locale == MailLocale.PL;
        return build(recipient, pl ? "Test poczty — " + organization : "Mail test — " + organization, organization,
                pl ? "Konfiguracja poczty działa" : "Mail configuration works",
                pl ? "Ta wiadomość potwierdza, że HDInbox może wysyłać e-maile przez skonfigurowany serwer SMTP."
                        : "This message confirms that HDInbox can send e-mail through the configured SMTP server.",
                null, null, pl ? "Wiadomość testowa wysłana przez administratora." : "Test message sent by an administrator.");
    }

    private static String greeting(boolean pl, String name) {
        String safe = clean(name);
        if (safe == null || safe.isBlank()) return pl ? "Dzień dobry," : "Hello,";
        return (pl ? "Cześć " : "Hi ") + safe + ",";
    }

    private static OutgoingMail build(String recipient, String subject, String organization, String heading,
            String body, String action, String link, String footer) {
        String text = clean(heading) + "\n\n" + clean(body) + "\n\n"
                + (link == null ? "" : clean(action) + ": " + link + "\n\n")
                + clean(footer) + "\n-- \n" + clean(organization) + "\n";
        String html = """
                <!DOCTYPE html><html><body style="margin:0;background:#f5f3ff;font-family:Inter,Segoe UI,Arial,sans-serif;color:#1e1b2e">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center" style="padding:32px 16px">
                <table role="presentation" width="560" cellpadding="0" cellspacing="0" style="max-width:560px;background:#ffffff;border-radius:12px;border:1px solid #e4defc">
                <tr><td style="padding:20px 28px;border-bottom:1px solid #eeeafc;font-size:13px;font-weight:600;color:#6d28d9">%s</td></tr>
                <tr><td style="padding:28px">
                <h1 style="margin:0 0 12px;font-size:20px;line-height:28px">%s</h1>
                <p style="margin:0 0 20px;font-size:14px;line-height:22px;white-space:pre-line">%s</p>
                %s
                <p style="margin:24px 0 0;font-size:12px;line-height:18px;color:#6b6782">%s</p>
                </td></tr></table></td></tr></table></body></html>
                """.formatted(
                escape(organization), escape(heading), escape(body),
                link == null ? "" : "<p style=\"margin:0\"><a href=\"" + escape(link)
                        + "\" style=\"display:inline-block;background:#6d28d9;color:#ffffff;text-decoration:none;font-size:14px;font-weight:600;padding:10px 18px;border-radius:8px\">"
                        + escape(action) + "</a></p><p style=\"margin:12px 0 0;font-size:12px;color:#6b6782;word-break:break-all\">"
                        + escape(link) + "</p>",
                escape(footer));
        return new OutgoingMail(recipient, singleLine(subject), text, html);
    }

    static String singleLine(String value) {
        String cleaned = clean(value);
        return cleaned == null ? "" : cleaned.replaceAll("\\s+", " ").strip();
    }

    private static String clean(String value) {
        if (value == null) return null;
        // Drop control characters except newline/tab so no variable can inject headers or markup.
        return value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
    }

    private static String escape(String value) {
        String cleaned = clean(value);
        if (cleaned == null) return "";
        StringBuilder escaped = new StringBuilder(cleaned.length());
        for (char character : cleaned.toCharArray()) {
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
}
