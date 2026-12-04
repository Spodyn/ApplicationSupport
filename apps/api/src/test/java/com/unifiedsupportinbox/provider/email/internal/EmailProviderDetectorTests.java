package com.unifiedsupportinbox.provider.email.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EmailProviderDetectorTests {

    private final List<String> lookedUp = new ArrayList<>();
    private final EmailProviderDetector detector = new EmailProviderDetector(domain -> {
        lookedUp.add(domain);
        return Map.of("firma.pl", List.of("aspmx.l.google.com"), "biuro.eu", List.of("mx.zoho.eu"),
                "corp.example", List.of("corp-example.mail.protection.outlook.com"), "self.example", List.of("mail.self.example"))
                .getOrDefault(domain, List.of());
    });

    @Test
    void consumerDomainsAreMatchedWithoutDns() {
        assertThat(detector.presetFor("ania@gmail.com")).isEqualTo("gmail");
        assertThat(detector.presetFor("Jan@WP.PL")).isEqualTo("wp");
        assertThat(detector.presetFor("x@op.pl")).isEqualTo("onet");
        assertThat(detector.presetFor("x@icloud.com")).isEqualTo("icloud");
        assertThat(detector.presetFor("x@hotmail.com")).isEqualTo("microsoft");
        assertThat(lookedUp).isEmpty();
    }

    @Test
    void companyDomainsFollowTheirMxRecords() {
        assertThat(detector.presetFor("support@firma.pl")).isEqualTo("gmail");
        assertThat(detector.presetFor("support@biuro.eu")).isEqualTo("zoho");
        assertThat(detector.presetFor("support@corp.example")).isEqualTo("microsoft");
        assertThat(detector.presetFor("support@self.example")).isEqualTo("custom");
    }

    @Test
    void invalidInputNeverReachesDns() {
        assertThat(detector.presetFor("not an address")).isEqualTo("custom");
        assertThat(detector.presetFor("x@localhost")).isEqualTo("custom");
        assertThat(detector.presetFor("x@" + "a".repeat(300) + ".pl")).isEqualTo("custom");
        assertThat(detector.presetFor(null)).isEqualTo("custom");
        assertThat(lookedUp).isEmpty();
    }
}
