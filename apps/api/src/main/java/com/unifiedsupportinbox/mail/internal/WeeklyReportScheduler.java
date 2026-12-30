package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.internal.MailRuleRepository.Recipient;
import com.unifiedsupportinbox.mail.internal.MailRuleRepository.Rule;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * DEC-WEEKLY-REPORT-001: on Monday from 08:00 in the business-hours time zone, queues one summary of the previous
 * ISO week (Monday–Sunday) for every recipient of an enabled e-mail rule that selects {@code weekly_report}. The
 * deduplication key holds the ISO week, so restarts and several instances still send it once. The report is
 * metadata only: counts, durations, channel names and the references of the oldest open Cases.
 */
@Component
class WeeklyReportScheduler {

    static final String EVENT = "weekly_report";
    static final int SEND_FROM_HOUR = 8;
    private static final Logger LOGGER = LoggerFactory.getLogger(WeeklyReportScheduler.class);
    private static final Duration TTL = Duration.ofHours(24);
    private static final int TOP = 5;

    private final MailSettingsRepository settings;
    private final MailRuleRepository rules;
    private final MailDeliveryRepository deliveries;
    private final MailCredentialCipher cipher;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final boolean scheduled;

    WeeklyReportScheduler(MailSettingsRepository settings, MailRuleRepository rules, MailDeliveryRepository deliveries,
            MailCredentialCipher cipher, JdbcTemplate jdbc, ObjectMapper json,
            @Value("${usi.mail.weekly-report.enabled:true}") boolean scheduled) {
        this.settings = settings;
        this.rules = rules;
        this.deliveries = deliveries;
        this.cipher = cipher;
        this.jdbc = jdbc;
        this.json = json;
        this.scheduled = scheduled;
    }

    @Scheduled(fixedDelayString = "${usi.mail.weekly-report.poll-interval:15m}", initialDelayString = "${usi.mail.weekly-report.initial-delay:1m}")
    void poll() {
        if (!scheduled) return;
        try {
            runOnce(Instant.now());
        } catch (RuntimeException exception) {
            LOGGER.warn("Weekly report scheduling failed; reason={}", exception.getClass().getSimpleName());
        }
    }

    /** Queues the report for the week before {@code now} when it is due; returns the number of new e-mails. */
    int runOnce(Instant now) {
        if (!settings.enabled()) return 0;
        ZoneId zone = zone();
        ZonedDateTime local = now.atZone(zone);
        if (local.getDayOfWeek() != DayOfWeek.MONDAY || local.getHour() < SEND_FROM_HOUR) return 0;
        List<Rule> matching = rules.listEnabled().stream().filter(rule -> rule.eventTypes().contains(EVENT)).toList();
        if (matching.isEmpty()) return 0;
        Map<String, UUID> recipients = new LinkedHashMap<>(); // address → the first rule that selected it
        matching.forEach(rule -> resolve(rule.recipients()).forEach(address -> recipients.putIfAbsent(address, rule.id())));
        if (recipients.isEmpty()) return 0;

        LocalDate weekStart = local.toLocalDate().minusWeeks(1);
        String week = isoWeek(weekStart);
        byte[] ciphertext = cipher.encrypt(MailCredentialCipher.PAYLOAD, json.writeValueAsBytes(report(weekStart, zone, week, now)));
        String locale = settings.organization().locale().code();
        Instant expiresAt = now.plus(TTL);
        int queued = 0;
        for (Map.Entry<String, UUID> recipient : recipients.entrySet()) {
            if (deliveries.insertIfAbsent("weekly-report:" + week + "|" + recipient.getKey(), "NOTIFICATION", MailTemplates.WEEKLY_REPORT,
                    recipient.getKey(), locale, recipient.getValue(), null, ciphertext, expiresAt)) queued++;
        }
        return queued;
    }

    static String isoWeek(LocalDate date) {
        return "%d-W%02d".formatted(date.get(IsoFields.WEEK_BASED_YEAR), date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    private ZoneId zone() {
        List<String> zones = jdbc.queryForList("SELECT timezone_id FROM business_hours WHERE active", String.class);
        try {
            return zones.isEmpty() ? ZoneId.of("UTC") : ZoneId.of(zones.getFirst());
        } catch (RuntimeException invalid) {
            return ZoneId.of("UTC");
        }
    }

    Map<String, Object> report(LocalDate weekStart, ZoneId zone, String week, Instant now) {
        Timestamp from = Timestamp.from(weekStart.atStartOfDay(zone).toInstant());
        Timestamp to = Timestamp.from(weekStart.plusWeeks(1).atStartOfDay(zone).toInstant());
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("week", week);
        report.put("from", weekStart.toString());
        report.put("to", weekStart.plusDays(6).toString());
        report.put("timezone", zone.getId());
        report.put("created", count("SELECT count(*) FROM cases WHERE created_at >= ? AND created_at < ?", from, to));
        report.put("resolved", count("SELECT count(*) FROM cases WHERE resolved_at >= ? AND resolved_at < ?", from, to));
        report.put("open", count("""
                SELECT count(*) FROM cases WHERE status IN ('NEW', 'VERIFICATION', 'WAITING_FOR_CUSTOMER', 'PARTIALLY_IGNORED')
                """));
        jdbc.query("""
                SELECT count(*),
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY greatest(0, extract(epoch FROM first_response_completed_at - first_response_started_at)
                           - total_paused_seconds))
                FROM case_sla WHERE first_response_completed_at >= ? AND first_response_completed_at < ?
                """, rs -> {
            report.put("responded", rs.getLong(1));
            double median = rs.getDouble(2);
            report.put("medianFirstResponseSeconds", rs.wasNull() ? null : Math.round(median));
        }, from, to);
        jdbc.query("""
                SELECT count(*), count(*) FILTER (WHERE first_response_completed_at IS NOT NULL AND first_response_completed_at <= first_response_due_at)
                FROM case_sla WHERE first_response_due_at >= ? AND first_response_due_at < ? AND first_response_due_at <= ?
                """, rs -> {
            report.put("slaDue", rs.getLong(1));
            report.put("slaMet", rs.getLong(2));
        }, from, to, Timestamp.from(now));
        report.put("channels", jdbc.query("""
                SELECT c.provider, ch.name, count(*) AS total FROM cases c JOIN channels ch ON ch.id = c.channel_id
                WHERE c.created_at >= ? AND c.created_at < ?
                GROUP BY c.provider, ch.name ORDER BY total DESC, ch.name LIMIT ?
                """, (rs, row) -> Map.of("provider", rs.getString(1), "channel", rs.getString(2), "count", rs.getLong(3)), from, to, TOP));
        report.put("oldestOpen", jdbc.query("""
                SELECT c.id, c.reference, cu.name, c.created_at FROM cases c JOIN customers cu ON cu.id = c.customer_id
                WHERE c.status IN ('NEW', 'VERIFICATION', 'WAITING_FOR_CUSTOMER', 'PARTIALLY_IGNORED')
                ORDER BY c.created_at, c.id LIMIT ?
                """, (rs, row) -> Map.of("caseId", rs.getObject(1).toString(), "reference", rs.getString(2), "customer", rs.getString(3),
                "ageDays", Math.max(0, Duration.between(rs.getTimestamp(4).toInstant(), now).toDays())), TOP));
        return report;
    }

    private long count(String sql, Object... parameters) {
        Long value = jdbc.queryForObject(sql, Long.class, parameters);
        return value == null ? 0 : value;
    }

    private List<String> resolve(List<Recipient> recipients) {
        Set<String> result = new LinkedHashSet<>();
        for (Recipient recipient : recipients) {
            switch (recipient.type()) {
                case "ADDRESS" -> result.add(recipient.value());
                case "ADMINS" -> result.addAll(jdbc.queryForList("""
                        SELECT lower(email) FROM users
                        WHERE role IN ('ADMIN', 'SUPERADMIN') AND active AND NOT (role = 'SUPERADMIN' AND password_hash IS NULL) AND (valid_until IS NULL OR valid_until > now())
                        ORDER BY email
                        """, String.class));
                default -> { } // A weekly summary belongs to no single Case, so "Case owner" selects nobody.
            }
        }
        return result.stream().filter(MailAddresses::valid).toList();
    }
}
