package com.unifiedsupportinbox.sla;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BusinessTimeCalculatorTests {
    private final BusinessTimeCalculator calculator = new BusinessTimeCalculator();
    private final BusinessHoursScheduleView schedule = new BusinessHoursScheduleView(UUID.randomUUID(), "Europe/Warsaw", true,
            List.of(new BusinessHoursScheduleView.Interval(1, "09:00", "17:00")), List.of(), "test", Instant.EPOCH);

    @Test void allDayIncludesTheLastMinuteAndUsesLocalMidnightAcrossDst() {
        var allDay = new BusinessHoursScheduleView(UUID.randomUUID(), "Europe/Warsaw", true,
                java.util.stream.IntStream.rangeClosed(1, 7)
                        .mapToObj(day -> new BusinessHoursScheduleView.Interval(day, "00:00", "24:00")).toList(),
                List.of(), "test", Instant.EPOCH);
        Instant springStart = Instant.parse("2026-03-28T23:00:00Z");
        Instant springEnd = Instant.parse("2026-03-29T22:00:00Z");
        assertThat(calculator.measure(allDay, springStart, springEnd)).isEqualTo(Duration.ofHours(23));
        assertThat(calculator.add(allDay, springStart, Duration.ofHours(23))).isEqualTo(springEnd);
        assertThat(calculator.measure(allDay, Instant.parse("2026-10-24T22:00:00Z"),
                Instant.parse("2026-10-25T23:00:00Z"))).isEqualTo(Duration.ofHours(25));
        assertThat(calculator.measure(allDay, Instant.parse("2026-03-29T21:59:00Z"), springEnd))
                .isEqualTo(Duration.ofMinutes(1));
        assertThat(calculator.opening(allDay, springEnd).open()).isTrue();
    }

    @Test void allDayHonorsClosedAndPartialDateExceptions() {
        var allDay = new BusinessHoursScheduleView(UUID.randomUUID(), "UTC", true,
                java.util.stream.IntStream.rangeClosed(1, 7)
                        .mapToObj(day -> new BusinessHoursScheduleView.Interval(day, "00:00", "24:00")).toList(),
                List.of(new BusinessHoursScheduleView.ScheduleException(LocalDate.parse("2026-12-25"),
                                "CLOSED", null, null, "Holiday"),
                        new BusinessHoursScheduleView.ScheduleException(LocalDate.parse("2026-12-26"),
                                "OVERRIDE", "22:00", "24:00", "Evening")), "test", Instant.EPOCH);
        Instant start = Instant.parse("2026-12-24T23:59:00Z");
        Instant end = Instant.parse("2026-12-27T00:00:00Z");
        assertThat(calculator.measure(allDay, start, end)).isEqualTo(Duration.ofMinutes(121));
        assertThat(calculator.nextOpening(allDay, Instant.parse("2026-12-25T12:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-26T22:00:00Z"));
    }

    @Test void allDayWithBreakHasOnlyTheDeclaredClosureAndNoMidnightGap() {
        var split = new BusinessHoursScheduleView(UUID.randomUUID(), "UTC", true,
                List.of(new BusinessHoursScheduleView.Interval(1, "00:00", "12:00"),
                        new BusinessHoursScheduleView.Interval(1, "13:00", "24:00"),
                        new BusinessHoursScheduleView.Interval(2, "00:00", "24:00")),
                List.of(), "test", Instant.EPOCH);
        Instant start = Instant.parse("2026-11-30T11:30:00Z");
        Instant end = Instant.parse("2026-12-01T00:30:00Z");
        assertThat(calculator.measure(split, start, end)).isEqualTo(Duration.ofHours(12));
        assertThat(calculator.add(split, start, Duration.ofHours(12))).isEqualTo(end);
        assertThat(calculator.opening(split, Instant.parse("2026-11-30T12:30:00Z")))
                .isEqualTo(new BusinessTimeCalculator.Opening(false, null, Instant.parse("2026-11-30T13:00:00Z")));
        assertThat(calculator.opening(split, Instant.parse("2026-12-01T00:00:00Z")).open()).isTrue();
    }

    @Test void skipsWeekendAndMeasuresOnlyOpenTime() {
        Instant friday = Instant.parse("2026-03-06T15:00:00Z"); // 16:00 Warsaw
        assertThat(calculator.add(schedule, friday, Duration.ofHours(2))).isEqualTo(Instant.parse("2026-03-09T10:00:00Z"));
        assertThat(calculator.measure(schedule, friday, Instant.parse("2026-03-09T10:00:00Z"))).isEqualTo(Duration.ofHours(2));
    }

    @Test void reportsCurrentOrNextOpeningWithoutInventingAnUnavailableTime() {
        assertThat(calculator.opening(schedule, Instant.parse("2026-03-09T10:00:00Z")))
                .isEqualTo(new BusinessTimeCalculator.Opening(true, Instant.parse("2026-03-09T10:00:00Z"), null));
        assertThat(calculator.opening(schedule, Instant.parse("2026-03-09T17:00:00Z")))
                .isEqualTo(new BusinessTimeCalculator.Opening(false, null, Instant.parse("2026-03-16T08:00:00Z")));
        BusinessHoursScheduleView empty = new BusinessHoursScheduleView(UUID.randomUUID(), "Europe/Warsaw", true,
                List.of(), List.of(), "test", Instant.EPOCH);
        assertThat(calculator.opening(empty, Instant.parse("2026-03-09T10:00:00Z")).nextOpening()).isNull();
    }

    @Test void liveClockIntervalsHonorSplitOvernightHoursAndTheHolidayOnTheSecondDay() {
        var overnight = new BusinessHoursScheduleView(UUID.randomUUID(), "Europe/Warsaw", true,
                List.of(new BusinessHoursScheduleView.Interval(1, "22:00", "23:59"),
                        new BusinessHoursScheduleView.Interval(2, "00:00", "05:00"),
                        new BusinessHoursScheduleView.Interval(3, "00:00", "05:00")),
                List.of(new BusinessHoursScheduleView.ScheduleException(LocalDate.parse("2026-03-10"),
                        "CLOSED", null, null, "Holiday")), "test", Instant.EPOCH);
        Instant start = Instant.parse("2026-03-09T22:58:00Z");
        Instant end = Instant.parse("2026-03-11T00:02:00Z");
        assertThat(calculator.intervals(overnight, start, end)).containsExactly(
                new BusinessTimeCalculator.Window(start, Instant.parse("2026-03-09T22:59:00Z")),
                new BusinessTimeCalculator.Window(Instant.parse("2026-03-10T23:00:00Z"), end));
        assertThat(calculator.measure(overnight, start, end)).isEqualTo(Duration.ofMinutes(63));
    }

    @Test void aSnapshotKeepsEarlierRulesUntilTheChangeAndTheNewRulesAfterwards() {
        var daytime = utc(new BusinessHoursScheduleView.Interval(1, "09:00", "17:00"));
        var always = utc(java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(day -> new BusinessHoursScheduleView.Interval(day, "00:00", "24:00"))
                .toArray(BusinessHoursScheduleView.Interval[]::new));
        Instant change = Instant.parse("2026-03-09T20:00:00Z"); // Monday evening, closed under the old rules
        var snapshot = daytime.followedBy(always, change);
        Instant start = Instant.parse("2026-03-09T16:50:00Z");

        // Ten minutes were consumed before closing; the remaining five continue from the change.
        assertThat(calculator.add(snapshot, start, Duration.ofMinutes(15))).isEqualTo(change.plusSeconds(300));
        assertThat(calculator.add(snapshot, start, Duration.ofMinutes(10))).isEqualTo(Instant.parse("2026-03-09T17:00:00Z"));
        assertThat(calculator.measure(snapshot, start, change.plusSeconds(300))).isEqualTo(Duration.ofMinutes(15));
        assertThat(calculator.measure(snapshot, change.plusSeconds(60), change.plusSeconds(120)))
                .isEqualTo(Duration.ofMinutes(1));
        assertThat(calculator.intervals(snapshot, start, change.plusSeconds(60))).containsExactly(
                new BusinessTimeCalculator.Window(start, Instant.parse("2026-03-09T17:00:00Z")),
                new BusinessTimeCalculator.Window(change, change.plusSeconds(60)));
        assertThat(calculator.nextOpening(snapshot, Instant.parse("2026-03-09T18:00:00Z"))).isEqualTo(change);
        assertThat(calculator.opening(snapshot, start).open()).isTrue();
        // A later change keeps both earlier periods: nothing more is consumed until the next Monday.
        var twice = snapshot.followedBy(daytime, change.plusSeconds(120));
        assertThat(calculator.add(twice, start, Duration.ofMinutes(15))).isEqualTo(Instant.parse("2026-03-16T09:03:00Z"));
    }

    @Test void snapshotsForgetUnusedHistoryAndCompareRulesWithoutNotes() {
        var first = utc(new BusinessHoursScheduleView.Interval(1, "09:00", "17:00"));
        var second = utc(new BusinessHoursScheduleView.Interval(2, "09:00", "17:00"));
        Instant change = Instant.parse("2026-03-09T20:00:00Z");
        var snapshot = first.followedBy(second, change);

        assertThat(snapshot.sameRules(second)).isTrue();
        assertThat(snapshot.sameRules(first)).isFalse();
        assertThat(snapshot.forgetBefore(change.minusSeconds(1))).isEqualTo(snapshot);
        assertThat(snapshot.forgetBefore(change).previous()).isNull();
        assertThat(holiday(first, "a").sameRules(holiday(first, "b"))).isTrue();
        assertThat(holiday(first, "a").sameRules(first)).isFalse();
    }

    @Test void snapshotJsonOmitsMissingHistoryAndOlderReadersIgnoreUnknownFields() {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var first = utc(new BusinessHoursScheduleView.Interval(1, "09:00", "17:00"));
        assertThat(mapper.writeValueAsString(first)).doesNotContain("previous");
        var snapshot = first.followedBy(first, Instant.parse("2026-03-09T20:00:00Z"));
        assertThat(mapper.readValue(mapper.writeValueAsString(snapshot), BusinessHoursScheduleView.class))
                .isEqualTo(snapshot);
        // The previous application version reads a newer snapshot the same way after a rollback.
        String newer = mapper.writeValueAsString(first).replaceFirst("[{]", "{\"addedLater\":{\"x\":1},");
        assertThat(mapper.readValue(newer, BusinessHoursScheduleView.class)).isEqualTo(first);
    }

    private static BusinessHoursScheduleView utc(BusinessHoursScheduleView.Interval... intervals) {
        return new BusinessHoursScheduleView(UUID.randomUUID(), "UTC", true, List.of(intervals), List.of(), "test",
                Instant.EPOCH);
    }

    private static BusinessHoursScheduleView holiday(BusinessHoursScheduleView base, String note) {
        return new BusinessHoursScheduleView(base.id(), base.timezone(), true, base.intervals(), List.of(
                new BusinessHoursScheduleView.ScheduleException(LocalDate.parse("2026-12-25"), "CLOSED", null, null,
                        note)), "test", Instant.EPOCH);
    }
}
