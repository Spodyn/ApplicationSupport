package com.unifiedsupportinbox.sla.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleView;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleCatalog;
import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BusinessHoursService implements BusinessHoursScheduleCatalog {

    private static final String MANAGE_SCHEDULE = "manage_schedule";
    private static final Pattern HH_MM = Pattern.compile("^(?:[01]\\d|2[0-3]):[0-5]\\d$");
    private static final int MAX_INTERVALS = 64;

    private final BusinessHoursRepository schedules;
    private final AuditEventStore auditEvents;
    private final OpenCaseCalendarService openCases;

    BusinessHoursService(BusinessHoursRepository schedules, AuditEventStore auditEvents,
            OpenCaseCalendarService openCases) {
        this.schedules = schedules;
        this.auditEvents = auditEvents;
        this.openCases = openCases;
    }

    @Transactional(readOnly = true)
    BusinessHoursScheduleView getActive(Authentication actor) {
        requireManageSchedule(actor);
        return schedules.findActive()
                .orElseThrow(() -> new IllegalStateException("Active business-hours schedule is missing."));
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<BusinessHoursScheduleView> findActiveSchedule() {
        return schedules.findActive();
    }

    @Override
    @Transactional
    public java.util.Optional<BusinessHoursScheduleView> findActiveScheduleForNewCase() {
        schedules.lockActiveForShare();
        return schedules.findActive();
    }

    @Transactional
    BusinessHoursScheduleView replaceActive(
            Authentication actor,
            String timezone,
            List<IntervalInput> intervalInputs) {
        requireManageSchedule(actor);
        String normalizedTimezone = normalizeTimezone(timezone);
        List<BusinessHoursIntervalValue> intervals = normalizeIntervals(intervalInputs);
        BusinessHoursScheduleView before = schedules.findActive().orElse(null);
        BusinessHoursScheduleView updated = schedules.replaceActive(normalizedTimezone, intervals, actor.getName());
        auditEvents.appendChange(AuditActors.type(actor), AuditActors.userId(actor), "SCHEDULE_UPDATED", "SCHEDULE",
                updated.id(), before, updated, java.util.Map.of("timezone", updated.timezone(), "intervalCount", intervals.size()));
        openCases.apply(updated);
        return updated;
    }

    @Transactional
    BusinessHoursScheduleView replaceExceptions(Authentication actor, List<ExceptionInput> inputs) {
        requireManageSchedule(actor);
        schedules.lockActive();
        BusinessHoursScheduleView active = schedules.findActive()
                .orElseThrow(() -> new IllegalStateException("Active business-hours schedule is missing."));
        List<ScheduleExceptionValue> values = new ArrayList<>();
        if (inputs != null) for (ExceptionInput input : inputs) {
            if (input == null || input.date() == null || input.type() == null) throw ApiProblemException.validationFailed("Schedule exception date and type are required.");
            LocalDate date;
            try { date = LocalDate.parse(input.date()); } catch (DateTimeException exception) { throw ApiProblemException.validationFailed("Schedule exception date must use ISO-8601 format."); }
            String type = input.type().strip().toUpperCase(java.util.Locale.ROOT);
            if (!List.of("CLOSED", "OPEN", "OVERRIDE").contains(type)) throw ApiProblemException.validationFailed("Schedule exception type must be CLOSED, OPEN or OVERRIDE.");
            LocalTime start = input.start() == null ? null : parseWallClock(input.start(), "exception start");
            String end = input.end() == null ? null : parseEnd(input.end());
            if ("CLOSED".equals(type) ? start != null || end != null : start == null || end == null || !beforeEnd(start, end)) throw ApiProblemException.validationFailed("Schedule exception interval is invalid.");
            values.add(new ScheduleExceptionValue(date, type, start, end, input.note()));
        }
        schedules.replaceExceptions(active.id(), List.copyOf(values));
        BusinessHoursScheduleView updated = schedules.findActive().orElseThrow();
        auditEvents.appendChange(AuditActors.type(actor), AuditActors.userId(actor), "SCHEDULE_EXCEPTIONS_UPDATED",
                "SCHEDULE", updated.id(), active, updated, java.util.Map.of("exceptionCount", values.size()));
        openCases.apply(updated);
        return updated;
    }

    private static String normalizeTimezone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            throw ApiProblemException.validationFailed("Organization timezone is required.");
        }
        String normalized = timezone.strip();
        if (normalized.length() > 128) {
            throw ApiProblemException.validationFailed("Organization timezone is too long.");
        }
        try {
            ZoneId.of(normalized);
        } catch (DateTimeException exception) {
            throw ApiProblemException.validationFailed("Organization timezone must be a valid IANA timezone id.");
        }
        if (!ZoneId.getAvailableZoneIds().contains(normalized)) {
            throw ApiProblemException.validationFailed("Organization timezone must be a valid IANA timezone id.");
        }
        return normalized;
    }

    private static List<BusinessHoursIntervalValue> normalizeIntervals(List<IntervalInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw ApiProblemException.validationFailed(
                    "Active weekly business-hours schedule must contain at least one opening interval.");
        }
        if (inputs.size() > MAX_INTERVALS) {
            throw ApiProblemException.validationFailed("Weekly business-hours schedule contains too many intervals.");
        }

        List<BusinessHoursIntervalValue> intervals = new ArrayList<>(inputs.size());
        for (IntervalInput input : inputs) {
            if (input == null || input.dayOfWeek() == null || input.dayOfWeek() < 1 || input.dayOfWeek() > 7) {
                throw ApiProblemException.validationFailed("Business-hours dayOfWeek must be between 1 and 7.");
            }
            LocalTime start = parseWallClock(input.start(), "start");
            String end = parseEnd(input.end());
            if (!beforeEnd(start, end)) {
                throw ApiProblemException.validationFailed(
                        "Business-hours intervals must end after they start; overnight hours must be split across days.");
            }
            intervals.add(new BusinessHoursIntervalValue(input.dayOfWeek(), start, end));
        }

        intervals.sort(Comparator.comparingInt(BusinessHoursIntervalValue::dayOfWeek)
                .thenComparing(BusinessHoursIntervalValue::start)
                .thenComparing(BusinessHoursIntervalValue::end));

        BusinessHoursIntervalValue previous = null;
        for (BusinessHoursIntervalValue current : intervals) {
            if (previous != null
                    && previous.dayOfWeek() == current.dayOfWeek()
                    && beforeEnd(current.start(), previous.end())) {
                throw ApiProblemException.validationFailed(
                        "Business-hours intervals for the same day must not overlap.");
            }
            previous = current;
        }
        return List.copyOf(intervals);
    }

    private static LocalTime parseWallClock(String value, String field) {
        if (value == null || !HH_MM.matcher(value).matches()) {
            throw ApiProblemException.validationFailed(
                    "Business-hours " + field + " must use HH:mm local wall-clock format.");
        }
        return LocalTime.parse(value);
    }

    /** 24:00 is only an exclusive end on this local date, never an opening time. */
    private static String parseEnd(String value) {
        return "24:00".equals(value) ? value : parseWallClock(value, "end").toString();
    }

    private static boolean beforeEnd(LocalTime start, String end) {
        return "24:00".equals(end) || start.isBefore(LocalTime.parse(end));
    }

    private static void requireManageSchedule(Authentication actor) {
        boolean allowed = actor != null
                && actor.isAuthenticated()
                && actor.getAuthorities().stream()
                        .anyMatch(authority -> MANAGE_SCHEDULE.equals(authority.getAuthority()));
        if (!allowed) throw ApiProblemException.accessDenied();
    }

    record IntervalInput(Integer dayOfWeek, String start, String end) {
    }
    record ExceptionInput(String date, String type, String start, String end, String note) {
    }
}

record BusinessHoursIntervalValue(int dayOfWeek, LocalTime start, String end) {
}

record ScheduleExceptionValue(LocalDate date, String type, LocalTime start, String end, String note) {
}
