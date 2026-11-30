package com.unifiedsupportinbox.sla;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Deterministic server-side business-time arithmetic over the persisted schedule view. */
public final class BusinessTimeCalculator {

    private static final int MAX_SEARCH_DAYS = 3_660;

    public Instant add(BusinessHoursScheduleView schedule, Instant start, Duration duration) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isNegative()) throw new IllegalArgumentException("duration must not be negative");
        if (duration.isZero()) return start;
        var previous = schedule.previous();
        if (previous != null && start.isBefore(previous.until())) {
            Duration earlier = measure(previous.schedule(), start, previous.until());
            if (earlier.compareTo(duration) >= 0) return add(previous.schedule(), start, duration);
            duration = duration.minus(earlier);
            start = previous.until();
        }
        ZoneId zone = ZoneId.of(schedule.timezone());
        Instant cursor = start;
        Duration remaining = duration;
        for (int days = 0; days < MAX_SEARCH_DAYS; days++) {
            LocalDate date = cursor.atZone(zone).toLocalDate();
            for (Window window : windows(schedule, date, zone)) {
                Instant from = cursor.isAfter(window.start()) ? cursor : window.start();
                if (!from.isBefore(window.end())) continue;
                Duration available = Duration.between(from, window.end());
                if (available.compareTo(remaining) >= 0) return from.plus(remaining);
                remaining = remaining.minus(available);
                cursor = window.end();
            }
            cursor = date.plusDays(1).atStartOfDay(zone).toInstant();
        }
        throw new IllegalArgumentException("No sufficient business time exists within the supported search range.");
    }

    public Duration measure(BusinessHoursScheduleView schedule, Instant from, Instant to) {
        if (to.isBefore(from)) throw new IllegalArgumentException("to must not be before from");
        var previous = schedule.previous();
        if (previous != null && from.isBefore(previous.until())) {
            if (!to.isAfter(previous.until())) return measure(previous.schedule(), from, to);
            return measure(previous.schedule(), from, previous.until()).plus(measure(schedule, previous.until(), to));
        }
        ZoneId zone = ZoneId.of(schedule.timezone());
        Duration result = Duration.ZERO;
        LocalDate date = from.atZone(zone).toLocalDate();
        LocalDate last = to.atZone(zone).toLocalDate();
        while (!date.isAfter(last)) {
            for (Window window : windows(schedule, date, zone)) {
                Instant start = from.isAfter(window.start()) ? from : window.start();
                Instant end = to.isBefore(window.end()) ? to : window.end();
                if (start.isBefore(end)) result = result.plus(Duration.between(start, end));
            }
            date = date.plusDays(1);
        }
        return result;
    }

    public Instant nextOpening(BusinessHoursScheduleView schedule, Instant at) {
        return opening(schedule, at).nextOpening();
    }

    /** UTC intervals, clipped to the requested live-clock horizon. */
    public List<Window> intervals(BusinessHoursScheduleView schedule, Instant from, Instant to) {
        var previous = schedule.previous();
        if (previous != null && from.isBefore(previous.until())) {
            if (!to.isAfter(previous.until())) return intervals(previous.schedule(), from, to);
            List<Window> combined = new ArrayList<>(intervals(previous.schedule(), from, previous.until()));
            combined.addAll(intervals(schedule, previous.until(), to));
            return List.copyOf(combined);
        }
        ZoneId zone = ZoneId.of(schedule.timezone());
        LocalDate date = from.atZone(zone).toLocalDate();
        LocalDate last = to.atZone(zone).toLocalDate();
        List<Window> result = new ArrayList<>();
        while (!date.isAfter(last)) {
            for (Window window : windows(schedule, date, zone)) {
                Instant start = window.start().isAfter(from) ? window.start() : from;
                Instant end = window.end().isBefore(to) ? window.end() : to;
                if (start.isBefore(end)) result.add(new Window(start, end));
            }
            date = date.plusDays(1);
        }
        return List.copyOf(result);
    }

    /** Reports the current state without inventing an opening for broken/legacy schedules. */
    public Opening opening(BusinessHoursScheduleView schedule, Instant at) {
        Objects.requireNonNull(schedule, "schedule");
        Objects.requireNonNull(at, "at");
        var previous = schedule.previous();
        if (previous != null && at.isBefore(previous.until())) {
            Opening earlier = opening(previous.schedule(), at);
            if (earlier.open() || (earlier.nextOpening() != null && earlier.nextOpening().isBefore(previous.until()))) {
                return earlier;
            }
            Opening later = opening(schedule, previous.until());
            return new Opening(false, null, later.open() ? previous.until() : later.nextOpening());
        }
        ZoneId zone = ZoneId.of(schedule.timezone());
        Instant cursor = at;
        for (int days = 0; days < MAX_SEARCH_DAYS; days++) {
            LocalDate date = cursor.atZone(zone).toLocalDate();
            for (Window window : windows(schedule, date, zone)) {
                if (!cursor.isBefore(window.end())) continue;
                if (!cursor.isBefore(window.start())) return new Opening(true, cursor, null);
                return new Opening(false, null, window.start());
            }
            cursor = date.plusDays(1).atStartOfDay(zone).toInstant();
        }
        return new Opening(false, null, null);
    }

    private static List<Window> windows(BusinessHoursScheduleView schedule, LocalDate date, ZoneId zone) {
        List<BusinessHoursScheduleView.ScheduleException> exceptions = schedule.exceptions().stream()
                .filter(value -> date.equals(value.date())).toList();
        if (exceptions.stream().anyMatch(value -> "CLOSED".equals(value.type()))) return List.of();
        List<TimeRange> ranges = exceptions.isEmpty()
                ? schedule.intervals().stream().filter(value -> value.dayOfWeek() == date.getDayOfWeek().getValue())
                        .map(value -> new TimeRange(value.start(), value.end())).toList()
                : exceptions.stream().filter(value -> "OPEN".equals(value.type()) || "OVERRIDE".equals(value.type()))
                        .map(value -> new TimeRange(value.start(), value.end())).toList();
        List<Window> windows = new ArrayList<>();
        for (TimeRange range : ranges) {
            ZonedDateTime start = LocalDateTime.of(date, LocalTime.parse(range.start())).atZone(zone);
            ZonedDateTime end = "24:00".equals(range.end())
                    ? date.plusDays(1).atStartOfDay(zone)
                    : LocalDateTime.of(date, LocalTime.parse(range.end())).atZone(zone);
            if (start.toInstant().isBefore(end.toInstant())) windows.add(new Window(start.toInstant(), end.toInstant()));
        }
        windows.sort(Comparator.comparing(Window::start));
        return windows;
    }

    private record TimeRange(String start, String end) {}
    public record Window(Instant start, Instant end) {}

    /** A null nextOpening is the explicit NO_FUTURE_OPENING configuration-fault result. */
    public record Opening(boolean open, Instant currentOpening, Instant nextOpening) {}
}
