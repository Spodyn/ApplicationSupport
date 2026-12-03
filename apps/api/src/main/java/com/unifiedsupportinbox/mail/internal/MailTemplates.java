package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailLocale;
import com.unifiedsupportinbox.mail.internal.MailTransport.OutgoingMail;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Fixed PL/EN templates. Every variable is HTML-escaped and stripped of control characters;
 * notification e-mail carries metadata only (DEC-SYSTEM-MAIL-001, contract section 14): never a
 * customer message body or attachment.
 */
final class MailTemplates {

    static final String ACCOUNT_RESET = "PASSWORD_RESET";
    static final String INVITATION = "INVITATION";
    static final String NOTIFICATION = "NOTIFICATION";
    static final String TEST = "TEST";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
            .withZone(ZoneId.of("UTC"));

    private static final Map<String, String[]> EVENTS = Map.of(
            "sla_breached", new String[] {"Przekroczone SLA", "SLA breached"},
            "sla_warning", new String[] {"Ostrzeżenie SLA", "SLA warning"},
            "unclaimed_too_long", new String[] {"Sprawa nieprzejęta zbyt długo", "Case unclaimed too long"},
            "in_progress_too_long", new String[] {"Sprawa w trakcie zbyt długo", "Case in progress too long"},
            "integration_disconnected", new String[] {"Rozłączona integracja", "Integration disconnected"});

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
                ? "Masz konto w Unified Support Inbox. Ustaw hasło, aby się zalogować. Link jest jednorazowy i ważny do " + TIME.format(expiresAt) + "."
                : "An account was created for you in Unified Support Inbox. Set a password to sign in. The link can be used once and is valid until " + TIME.format(expiresAt) + ".";
        String ignore = pl
                ? "Jeśli nie spodziewasz się tego zaproszenia, zignoruj tę wiadomość."
                : "If you did not expect this invitation, ignore this message.";
        return build(recipient, subject, organization, greeting(pl, name), intro, pl ? "Ustaw hasło" : "Set password", link, ignore);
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

    static OutgoingMail test(String recipient, MailLocale locale, String organization) {
        boolean pl = locale == MailLocale.PL;
        return build(recipient, pl ? "Test poczty — " + organization : "Mail test — " + organization, organization,
                pl ? "Konfiguracja poczty działa" : "Mail configuration works",
                pl ? "Ta wiadomość potwierdza, że Unified Support Inbox może wysyłać e-maile przez skonfigurowany serwer SMTP."
                        : "This message confirms that Unified Support Inbox can send e-mail through the configured SMTP server.",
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
