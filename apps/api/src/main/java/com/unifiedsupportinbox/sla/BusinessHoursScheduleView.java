package com.unifiedsupportinbox.sla;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A business calendar. The active organization schedule has no {@code previous} calendar. A Case snapshot
 * gains one each time the organization calendar changes, so time before the change keeps its original rules.
 */
public record BusinessHoursScheduleView(
        UUID id,
        String timezone,
        boolean active,
        List<Interval> intervals,
        List<ScheduleException> exceptions,
        String updatedBy,
        Instant updatedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) Previous previous) {

    public BusinessHoursScheduleView(UUID id, String timezone, boolean active, List<Interval> intervals,
            List<ScheduleException> exceptions, String updatedBy, Instant updatedAt) {
        this(id, timezone, active, intervals, exceptions, updatedBy, updatedAt, null);
    }

    /** Whether both describe the same opening rules from now on; exception notes do not affect time. */
    public boolean sameRules(BusinessHoursScheduleView other) {
        return timezone.equals(other.timezone) && intervals.equals(other.intervals)
                && rules(exceptions).equals(rules(other.exceptions));
    }

    /** This calendar until {@code at}, then {@code next}. */
    public BusinessHoursScheduleView followedBy(BusinessHoursScheduleView next, Instant at) {
        return new BusinessHoursScheduleView(next.id, next.timezone, next.active, next.intervals, next.exceptions,
                next.updatedBy, next.updatedAt, new Previous(at, this));
    }

    /** Drops calendars that ended before anything measured against this snapshot began. */
    public BusinessHoursScheduleView forgetBefore(Instant earliest) {
        if (previous == null) return this;
        Previous kept = previous.until().isAfter(earliest)
                ? new Previous(previous.until(), previous.schedule().forgetBefore(earliest)) : null;
        return new BusinessHoursScheduleView(id, timezone, active, intervals, exceptions, updatedBy, updatedAt, kept);
    }

    private static List<ScheduleException> rules(List<ScheduleException> values) {
        return values.stream()
                .map(value -> new ScheduleException(value.date(), value.type(), value.start(), value.end(), null))
                .toList();
    }

    public record Interval(int dayOfWeek, String start, String end) {
    }

    public record ScheduleException(
            LocalDate date,
            String type,
            String start,
            String end,
            String note) {
    }

    /** The calendar that applied before {@code until}. */
    public record Previous(Instant until, BusinessHoursScheduleView schedule) {
    }
}
