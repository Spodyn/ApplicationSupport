package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemFactory;
import com.unifiedsupportinbox.audit.AppLog;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * One server log line for every change, failure or slow request, and an App Logs entry when a signed-in person was refused
 * or got an error (DEC-LOG-VIEWS-001). Only the route is kept: never the address with its values, nor any content.
 */
final class RequestLogFilter extends OncePerRequestFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger("com.unifiedsupportinbox.request");
    private static final long SLOW_MILLISECONDS = 3000;
    /** A page that keeps failing must not fill the table. */
    static final int ENTRIES_PER_MINUTE = 30;

    private final AppLog appLog;
    private final Map<UUID, AtomicInteger> written = new ConcurrentHashMap<>();
    private volatile long minute;

    RequestLogFilter(AppLog appLog) {
        this.appLog = appLog;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long started = System.nanoTime();
        UsiSessionPrincipal user = user();
        boolean completed = false;
        try (MDC.MDCCloseable ignored = MDC.putCloseable("user", user == null ? "-" : user.email())) {
            try {
                chain.doFilter(request, response);
                completed = true;
            } finally {
                record(request, completed ? response.getStatus() : 500, user == null ? user() : user, (System.nanoTime() - started) / 1_000_000);
            }
        }
    }

    private void record(HttpServletRequest request, int status, UsiSessionPrincipal user, long milliseconds) {
        if (!request.getRequestURI().startsWith("/api/")) return;
        // The update agent asks for work every two seconds; only its failures are worth a line.
        boolean poll = request.getRequestURI().startsWith("/api/v1/platform-agent/");
        String route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern ? pattern : "unmatched";
        String code = request.getAttribute(ApiProblemFactory.PROBLEM_CODE_ATTRIBUTE) instanceof String value ? value : null;
        boolean read = request.getMethod().equals("GET") || request.getMethod().equals("HEAD");
        if (!read && !poll || status >= 400 || milliseconds >= SLOW_MILLISECONDS) {
            LOGGER.atLevel(status >= 500 ? org.slf4j.event.Level.ERROR : status >= 400 ? org.slf4j.event.Level.WARN : org.slf4j.event.Level.INFO)
                    .log("{} {} -> {} in {} ms{}", request.getMethod(), route, status, milliseconds, code == null ? "" : " " + code);
        }
        // An expired session (401) and a missing resource behind an old link (404) are not worth an entry.
        if (user == null || status < 400 || status == 401 || read && status == 404 || !withinLimit(user.userId())) return;
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("method", request.getMethod());
        details.put("route", route);
        try {
            appLog.append(new AppLog.Entry(user.userId(), "REQUEST_FAILED", "REQUEST", null, caseId(request), true, code, status,
                    request.getAttribute(ApiProblemFactory.CORRELATION_ID_ATTRIBUTE) instanceof String id ? id : null, details));
        } catch (RuntimeException unavailable) {
            LOGGER.warn("App log entry was not written: {}", unavailable.getClass().getSimpleName());
        }
    }

    private boolean withinLimit(UUID user) {
        long now = System.currentTimeMillis() / 60_000;
        if (now != minute) {
            minute = now;
            written.clear();
        }
        return written.computeIfAbsent(user, ignored -> new AtomicInteger()).incrementAndGet() <= ENTRIES_PER_MINUTE;
    }

    private static UUID caseId(HttpServletRequest request) {
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> values
                && values.get("caseId") instanceof String value) {
            try {
                return UUID.fromString(value);
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        return null;
    }

    private static UsiSessionPrincipal user() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UsiSessionPrincipal user ? user : null;
    }
}
