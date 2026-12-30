package com.unifiedsupportinbox.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MailSafetyTests {

    @Test
    void acceptsOnlyOnePlainAddressWithoutHeaderInjection() {
        assertThat(MailAddresses.valid("support@example.test")).isTrue();
        assertThat(MailAddresses.valid("Support <support@example.test>")).isFalse();
        assertThat(MailAddresses.valid("support@example.test\r\nBcc: x@evil.test")).isFalse();
        assertThat(MailAddresses.valid("a@example.test, b@example.test")).isFalse();
        assertThat(MailAddresses.valid("no-domain@localhost")).isFalse();
    }

    @Test
    void retriesBackOffExponentiallyAndAreCapped() {
        assertThat(MailDeliveryWorker.backoff(1)).isEqualTo(Duration.ofSeconds(30));
        assertThat(MailDeliveryWorker.backoff(2)).isEqualTo(Duration.ofSeconds(60));
        assertThat(MailDeliveryWorker.backoff(8)).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void templatesEscapeVariablesAndKeepSubjectsOnOneLine() {
        var mail = MailTemplates.notification("ops@example.test", "Acme\r\nBcc: x@evil.test", "sla_breached",
                "critical",
                new MailTemplates.CaseFacts("C-1<script>", "Customer & Co {rows}", null, null), "http://localhost:3000/cases?caseId=1");
        assertThat(mail.subject()).doesNotContain("\r").doesNotContain("\n").contains("SLA breached");
        assertThat(mail.html()).contains("C-1&lt;script&gt;").contains("Customer &amp; Co {rows}").doesNotContain("<script>");
        var reset = MailTemplates.passwordReset("a@example.test", "Acme", null, "http://x/activate#reset=t",
                Instant.parse("2026-12-03T10:00:00Z"));
        assertThat(reset.text()).contains("3 December 2026, 10:00 UTC").contains("http://x/activate#reset=t");
    }

    @Test
    void initialsComeFromTheNameOrTheAddress() {
        assertThat(MailTemplates.initials("Anna Maria Kowalska", "x@example.test")).isEqualTo("AK");
        assertThat(MailTemplates.initials("Zoe", "x@example.test")).isEqualTo("Z");
        assertThat(MailTemplates.initials(null, "ops@example.test")).isEqualTo("O");
    }

    /** Writes every template with sample data to target/mail-previews, so a design change can be looked at. */
    @Test
    void everyTemplateHasBothVersionsAndNoLongDashes() throws Exception {
        String link = "https://test.hdinbox.app/activate#reset=EXAMPLE-LINK-FOR-PREVIEW";
        Instant expires = Instant.parse("2026-12-30T15:05:00Z");
        var report = new tools.jackson.databind.ObjectMapper().readTree("""
                {"week":"2026-W52","from":"2026-12-21","to":"2026-12-27","timezone":"Europe/Warsaw","created":48,"resolved":45,"open":7,
                 "medianFirstResponseSeconds":840,"slaDue":46,"slaMet":43,
                 "channels":[{"channel":"support","provider":"SLACK","count":21},{"channel":"Helpdesk","provider":"TEAMS","count":17},{"channel":"Client Support","provider":"TELEGRAM","count":10}],
                 "oldestOpen":[{"reference":"CASE-00000118","customer":"Acme Retail","ageDays":6},{"reference":"CASE-00000131","customer":"Northwind","ageDays":1}]}
                """);
        var mails = new java.util.LinkedHashMap<String, MailTransport.OutgoingMail>();
        mails.put("1-password-reset", MailTemplates.passwordReset("a@example.test", "Test", "Anna Kowalska", link, expires));
        mails.put("2-invitation", MailTemplates.invitation("a@example.test", "Test", "Anna Kowalska", link.replace("reset", "invitation"), expires));
        mails.put("3-company-deletion", MailTemplates.companyDeletion("a@example.test", "HDInbox", "Example Company", "482 913", expires));
        mails.put("4-sla-breached", MailTemplates.notification("a@example.test", "Test", "sla_breached", "critical",
                new MailTemplates.CaseFacts("CASE-00000118", "Acme Retail", null, expires), "https://test.hdinbox.app/cases"));
        mails.put("5-integration-disconnected", MailTemplates.notification("a@example.test", "Test", "integration_disconnected", "critical", null, "https://test.hdinbox.app/settings?tab=integrations"));
        mails.put("6-weekly-report", MailTemplates.weeklyReport("a@example.test", "Test", report, "https://test.hdinbox.app"));
        mails.put("7-test", MailTemplates.test("a@example.test", "Test"));
        assertThat(mails.get("1-password-reset").html())
                .contains("<a href=\"mailto:a@example.test\" style=\"color:#E7E9F2;text-decoration:none\">a@example.test</a>");
        var folder = java.nio.file.Files.createDirectories(java.nio.file.Path.of("target", "mail-previews"));
        for (var picture : MailTemplates.PICTURES.entrySet()) {
            assertThat(new org.springframework.core.io.ClassPathResource(picture.getValue()).contentLength()).isBetween(100L, 100_000L);
            assertThat(mails.values()).allSatisfy(mail -> assertThat(mail.html()).contains("src=\"cid:" + picture.getKey() + "\""));
        }
        for (var mail : mails.entrySet()) {
            assertThat(mail.getValue().text()).as(mail.getKey()).isNotBlank().doesNotContain("\u2014", "\u2013", "<");
            assertThat(mail.getValue().html()).as(mail.getKey()).doesNotContain("\u2014", "\u2013", "<script", "%s", "src=\"http")
                    .doesNotContain("{");
            java.nio.file.Files.writeString(folder.resolve(mail.getKey() + ".html"), mail.getValue().html());
            java.nio.file.Files.writeString(folder.resolve(mail.getKey() + ".txt"), mail.getValue().subject() + "\n\n" + mail.getValue().text());
        }
    }
}
