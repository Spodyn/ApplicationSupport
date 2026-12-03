package com.unifiedsupportinbox.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailLocale;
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
        var mail = MailTemplates.notification("ops@example.test", MailLocale.EN, "Acme\r\nBcc: x@evil.test", "sla_breached",
                "critical", "C-1<script>", "Customer & Co", "http://localhost:3000/cases?caseId=1");
        assertThat(mail.subject()).doesNotContain("\r").doesNotContain("\n").contains("SLA breached");
        assertThat(mail.html()).contains("C-1&lt;script&gt;").contains("Customer &amp; Co").doesNotContain("<script>");
        var reset = MailTemplates.passwordReset("a@example.test", MailLocale.PL, "Acme", null, "http://x/activate#reset=t",
                Instant.parse("2026-12-03T10:00:00Z"));
        assertThat(reset.text()).contains("2026-12-03 10:00 UTC").contains("http://x/activate#reset=t");
    }
}
