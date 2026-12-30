package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemCode;
import com.unifiedsupportinbox.ApiProblemFactory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Bounds how fast one signed-in person, or one address without a session, may call the API, so that a runaway script
 * or a stolen session cannot take the whole installation down. Login attempts have their own stricter durable limits.
 */
final class ApiRequestBudgetFilter extends OncePerRequestFilter {

    private static final int CLEAN_ABOVE = 10_000;

    private final int perMinute;
    private final ApiProblemFactory problems;
    private final ObjectMapper mapper;
    private final LongSupplier nanos;
    private final ConcurrentHashMap<String, Budget> budgets = new ConcurrentHashMap<>();

    /** Requests still available at the given moment; they return evenly over a minute. */
    private record Budget(double available, long at) {}

    ApiRequestBudgetFilter(int perMinute, ApiProblemFactory problems, ObjectMapper mapper, LongSupplier nanos) {
        if (perMinute < 1) throw new IllegalArgumentException("The API request budget must be positive.");
        this.perMinute = perMinute;
        this.problems = problems;
        this.mapper = mapper;
        this.nanos = nanos;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!request.getRequestURI().startsWith("/api/") || spend(owner(request))) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType("application/problem+json");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Retry-After", "5");
        response.getWriter().write(mapper.writeValueAsString(problems.create(HttpStatus.TOO_MANY_REQUESTS,
                ApiProblemCode.RATE_LIMITED, "Too many requests", "Too many requests were made. Try again in a moment.",
                request, List.of())));
    }

    private static String owner(HttpServletRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UsiSessionPrincipal principal
                ? "user:" + principal.userId() : "address:" + request.getRemoteAddr();
    }

    private boolean spend(String owner) {
        long now = nanos.getAsLong();
        if (budgets.size() > CLEAN_ABOVE) budgets.values().removeIf(budget -> refilled(budget, now) >= perMinute);
        AtomicBoolean allowed = new AtomicBoolean();
        budgets.compute(owner, (key, budget) -> {
            double available = budget == null ? perMinute : refilled(budget, now);
            allowed.set(available >= 1);
            return new Budget(allowed.get() ? available - 1 : available, now);
        });
        return allowed.get();
    }

    private double refilled(Budget budget, long now) {
        return Math.min(perMinute, budget.available() + Math.max(0, now - budget.at()) * (perMinute / 60e9));
    }
}
