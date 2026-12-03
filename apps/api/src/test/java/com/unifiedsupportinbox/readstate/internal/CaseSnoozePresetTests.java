package com.unifiedsupportinbox.readstate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleCatalog;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleView;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleView.Interval;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CaseSnoozePresetTests {

    private static final List<Interval> WEEKDAYS = IntStream.rangeClosed(1, 5)
            .mapToObj(day -> new Interval(day, "09:00", "17:00")).toList();

    @Test
    void tomorrowIsTheNextBusinessOpeningAndSkipsTheWeekend() {
        var service = service("Europe/Warsaw", WEEKDAYS);
        // Wednesday 2026-12-02 20:15 Warsaw.
        assertThat(service.presetDeadline(CaseSnoozeService.Preset.TOMORROW, Instant.parse("2026-12-02T19:15:00Z")))
                .isEqualTo(Instant.parse("2026-12-03T08:00:00Z"));
        // Friday evening goes to Monday 09:00.
        assertThat(service.presetDeadline(CaseSnoozeService.Preset.TOMORROW, Instant.parse("2026-12-04T19:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-07T08:00:00Z"));
        // Early Thursday is still "tomorrow", never later the same day.
        assertThat(service.presetDeadline(CaseSnoozeService.Preset.TOMORROW, Instant.parse("2026-12-03T05:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-04T08:00:00Z"));
    }

    @Test
    void nextWeekIsMondayOpeningEvenWhenClickedOnMondayAndHonoursDst() {
        var service = service("Europe/Warsaw", WEEKDAYS);
        assertThat(service.presetDeadline(CaseSnoozeService.Preset.NEXT_WEEK, Instant.parse("2026-12-02T19:15:00Z")))
                .isEqualTo(Instant.parse("2026-12-07T08:00:00Z"));
        assertThat(service.presetDeadline(CaseSnoozeService.Preset.NEXT_WEEK, Instant.parse("2026-12-07T10:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-14T08:00:00Z"));
        // Thursday 2027-03-25 before the switch to CEST: Monday 09:00 is 07:00 UTC.
        assertThat(service.presetDeadline(CaseSnoozeService.Preset.NEXT_WEEK, Instant.parse("2027-03-25T12:00:00Z")))
                .isEqualTo(Instant.parse("2027-03-29T07:00:00Z"));
    }

    @Test
    void allDayCalendarUsesLocalMidnightAndMissingCalendarIsRejected() {
        var allDay = service("UTC", IntStream.rangeClosed(1, 7).mapToObj(day -> new Interval(day, "00:00", "24:00")).toList());
        assertThat(allDay.presetDeadline(CaseSnoozeService.Preset.TOMORROW, Instant.parse("2026-12-02T19:15:00Z")))
                .isEqualTo(Instant.parse("2026-12-03T00:00:00Z"));
        var missing = new CaseSnoozeService(null, null, null, null, null, Clock.systemUTC(), new BusinessHoursScheduleCatalog() {
            @Override public Optional<BusinessHoursScheduleView> findActiveSchedule() { return Optional.empty(); }
            @Override public Optional<BusinessHoursScheduleView> findActiveScheduleForNewCase() { return Optional.empty(); }
        });
        assertThatThrownBy(() -> missing.presetDeadline(CaseSnoozeService.Preset.TOMORROW, Instant.now()))
                .isInstanceOf(ApiProblemException.class);
    }

    private static CaseSnoozeService service(String timezone, List<Interval> intervals) {
        var schedule = new BusinessHoursScheduleView(UUID.randomUUID(), timezone, true, intervals, List.of(), "test", Instant.EPOCH);
        BusinessHoursScheduleCatalog catalog = new BusinessHoursScheduleCatalog() {
            @Override public Optional<BusinessHoursScheduleView> findActiveSchedule() { return Optional.of(schedule); }
            @Override public Optional<BusinessHoursScheduleView> findActiveScheduleForNewCase() { return Optional.of(schedule); }
        };
        return new CaseSnoozeService(null, null, null, null, null, Clock.systemUTC(), catalog);
    }
}
