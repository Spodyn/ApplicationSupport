package com.unifiedsupportinbox.ooo.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** DEC-SCREEN-REVIEW-P2-001 (#43): a bilingual out-of-office message renders the date in each language. */
class OutOfOfficeRenderTests {

    @Test
    void rendersPolishAndEnglishOpeningDatesInTheScheduleZone() {
        String template = "Dzień dobry {{customer_name}}, wracamy {{next_opening_date}} o {{next_opening_time}}.\n\n---\n\n"
                + "We are back on {{next_opening_date_en}} at {{next_opening_time}} ({{timezone}}).";
        String rendered = OutOfOfficeService.render(template, "Anna", Instant.parse("2026-12-07T07:00:00Z"), "Europe/Warsaw");
        assertThat(rendered).isEqualTo("Dzień dobry Anna, wracamy 7 grudnia 2026 o 08:00.\n\n---\n\n"
                + "We are back on December 7, 2026 at 08:00 (Europe/Warsaw).");
    }

    @Test
    void unknownOpeningStaysExplicitInBothLanguages() {
        assertThat(OutOfOfficeService.render("{{next_opening_date}} / {{next_opening_date_en}}", null, null, "UTC"))
                .isEqualTo("nieustalono / to be confirmed");
    }
}
