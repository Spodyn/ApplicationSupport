package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.audit.AppLog;
import com.unifiedsupportinbox.ApiProblemAccessDeniedHandler;
import com.unifiedsupportinbox.ApiProblemAuthenticationEntryPoint;
import com.unifiedsupportinbox.CorrelationIdFilter;
import com.unifiedsupportinbox.ApiProblemFactory;
import tools.jackson.databind.ObjectMapper;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

@Configuration
class BootstrapSecurityConfiguration {

    private static final RequestMatcher ATTACHMENT_PDF = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.GET, "/api/v1/cases/*/attachments/*/pdf/*");
    private static final String SLACK_EVENTS_PATH = "/api/v1/providers/slack/events";
    private static final String TELEGRAM_CALLBACK_PATH = "/api/v1/provider-callbacks/telegram";
    private static final String TEAMS_CALLBACK_PATH = "/api/v1/provider-callbacks/teams";
    /** DEC-WHATSAPP-CHANNEL-001: Meta verifies with GET and signs every POST with the app secret (X-Hub-Signature-256). */
    private static final String WHATSAPP_CALLBACK_PATH = "/api/v1/provider-callbacks/whatsapp/*";

    /** DEC-PLATFORM-001: server programs authenticate with their own bearer token, checked in the controllers. */
    private static final String PROVISIONING_PATH = "/api/v1/provisioning/**";
    private static final String PLATFORM_AGENT_PATH = "/api/v1/platform-agent/**";

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SessionUserRefreshFilter sessionUserRefreshFilter(
            UserAccountRepository users,
            PlatformOperators permissions,
            SecurityContextRepository securityContexts,
            TwoFactorService twoFactor,
            ApiProblemFactory problems,
            ObjectMapper mapper) {
        return new SessionUserRefreshFilter(users, permissions, securityContexts, twoFactor, problems, mapper);
    }

    @Bean
    CsrfCookieExposureFilter csrfCookieExposureFilter() {
        return new CsrfCookieExposureFilter();
    }

    @Bean
    CorrelationIdFilter correlationIdFilter() {
        return new CorrelationIdFilter();
    }

    @Bean
    SecurityFilterChain bootstrapSecurityFilterChain(
            HttpSecurity http,
            ApiProblemAuthenticationEntryPoint authenticationEntryPoint,
            ApiProblemAccessDeniedHandler accessDeniedHandler,
            SecurityContextRepository securityContexts,
            SessionUserRefreshFilter sessionUserRefreshFilter,
            CsrfCookieExposureFilter csrfCookieExposureFilter,
            CorrelationIdFilter correlationIdFilter, ApiProblemFactory problems, ObjectMapper mapper,
            AppLog appLog, SignInLog signIns,
            @Value("${usi.api.requests-per-minute:1800}") int requestsPerMinute) throws Exception {
        return http
                .securityContext(securityContext -> securityContext
                        .securityContextRepository(securityContexts)
                        .requireExplicitSave(true))
                .csrf(csrf -> {
                    csrf.spa();
                    csrf.ignoringRequestMatchers(SLACK_EVENTS_PATH, TELEGRAM_CALLBACK_PATH, TEAMS_CALLBACK_PATH, WHATSAPP_CALLBACK_PATH,
                            PROVISIONING_PATH, PLATFORM_AGENT_PATH);
                })
                .cors(cors -> cors.disable())
                .headers(headers -> headers
                        .contentSecurityPolicy(policy -> policy.policyDirectives(
                                "default-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"))
                        .frameOptions(frame -> frame.disable())
                        // Only a PDF attachment may be framed, and only by this application's own viewer.
                        .addHeaderWriter((request, response) -> response.setHeader("X-Frame-Options",
                                ATTACHMENT_PDF.matches(request) ? "SAMEORIGIN" : "DENY"))
                        .contentTypeOptions(contentType -> { })
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
                        .httpStrictTransportSecurity(hsts -> hsts
                                .maxAgeInSeconds(31_536_000)
                                .includeSubDomains(false)
                                .preload(false)))
                .requestCache(requestCache -> requestCache.disable())
                .exceptionHandling(exceptionHandling -> exceptionHandling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login", "/api/v1/auth/entry").permitAll()
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/auth/invitations/accept",
                                "/api/v1/auth/credentials/complete",
                                "/api/v1/auth/password-reset/request",
                                "/api/v1/auth/password-reset/complete").permitAll()
                        .requestMatchers(HttpMethod.POST, SLACK_EVENTS_PATH).permitAll()
                        .requestMatchers(HttpMethod.POST, TELEGRAM_CALLBACK_PATH).permitAll()
                        .requestMatchers(HttpMethod.POST, TEAMS_CALLBACK_PATH).permitAll()
                        .requestMatchers(HttpMethod.GET, WHATSAPP_CALLBACK_PATH).permitAll()
                        .requestMatchers(HttpMethod.POST, WHATSAPP_CALLBACK_PATH).permitAll()
                        .requestMatchers(PROVISIONING_PATH, PLATFORM_AGENT_PATH).permitAll()
                        .requestMatchers("/api/v1/platform/**").hasAuthority(PlatformOperators.OPERATOR)
                        .requestMatchers("/api/v1/users/me/two-factor", "/api/v1/users/me/two-factor/*").authenticated()
                        .requestMatchers(
                                "/api/v1/auth/logout",
                                "/api/v1/auth/me").authenticated()
                        .requestMatchers("/ws", "/ws/**").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/direct-messages/recipients",
                                "/api/v1/direct-messages/conversations",
                                "/api/v1/direct-messages/conversations/*",
                                "/api/v1/direct-messages/conversations/*/messages").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/direct-messages/conversations",
                                "/api/v1/direct-messages/conversations/*/messages").authenticated()
                        .requestMatchers(HttpMethod.PUT,
                                "/api/v1/direct-messages/conversations/*/read-position").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/cases").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/notifications/sla-reminders").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/notifications/sla-reminders/read").authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/cases/*/messages", "/api/v1/cases/*/mentions",
                                "/api/v1/cases/*/attachments/*",
                                "/api/v1/cases/*/attachments/*/preview").authenticated()
                        .requestMatchers(ATTACHMENT_PDF).authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/cases/*", "/api/v1/cases/*/activity").authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/cases/bulk",
                                "/api/v1/cases/*/claim",
                                "/api/v1/cases/*/internal-notes",
                                "/api/v1/cases/*/messages",
                                "/api/v1/cases/*/ask-customer",
                                "/api/v1/cases/*/resolve",
                                "/api/v1/cases/*/ignore",
                                "/api/v1/cases/*/snooze",
                                "/api/v1/cases/*/attachments",
                                "/api/v1/cases/*/attachments/*/scan",
                                "/api/v1/messages/*/retry",
                                "/api/v1/cases/read/mark-resolved").authenticated()
                        .requestMatchers(HttpMethod.DELETE,
                                "/api/v1/cases/*/snooze",
                                "/api/v1/cases/*/attachments/*").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/cases/*/read-position", "/api/v1/messages/*/reactions").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/admin/cases/*/assignees")
                                .hasAuthority("reassign_cases")
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/admin/cases/*/assign",
                                "/api/v1/admin/cases/*/reassign",
                                "/api/v1/admin/cases/*/unassign").hasAuthority("reassign_cases")
                        .requestMatchers(HttpMethod.POST, "/api/v1/admin/cases/*/force-resolve", "/api/v1/admin/cases/*/reopen")
                                .hasAuthority("force_resolve")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/admin/users/*/ignore-weight")
                                .hasAuthority(PermissionCatalog.MANAGE_USERS)
                        .requestMatchers("/api/v1/admin/users/**")
                                .hasAuthority(PermissionCatalog.MANAGE_USERS)
                        // DEC-ROLES-001: a custom account opens the sections it was given.
                        .requestMatchers(HttpMethod.GET, "/api/v1/admin/settings").hasAnyRole("ADMIN", "CUSTOM")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/admin/settings/sla-display").hasAuthority("manage_sla")
                        .requestMatchers("/api/v1/admin/settings/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/users/*/permissions")
                                .hasAuthority(PermissionCatalog.MANAGE_USERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/admin/users").hasRole("ADMIN")
                        .requestMatchers("/api/v1/admin/customers/**").hasAuthority(PermissionCatalog.MANAGE_INTEGRATIONS)
                        .requestMatchers("/api/v1/admin/assignment-rules", "/api/v1/admin/assignment-rules/**")
                                .hasAuthority(PermissionCatalog.MANAGE_INTEGRATIONS)
                        .requestMatchers("/api/v1/admin/integrations/**", "/api/v1/admin/channels/**", "/api/v1/admin/teams-conversation-settings")
                                .hasAuthority(PermissionCatalog.MANAGE_INTEGRATIONS)
                        .requestMatchers("/api/v1/admin/business-hours/**").hasAuthority("manage_schedule")
                        .requestMatchers("/api/v1/admin/out-of-office/**").hasAuthority("manage_schedule")
                        .requestMatchers("/api/v1/admin/sla-policy/**").hasAuthority("manage_sla")
                        .requestMatchers("/api/v1/admin/notifications/**").hasAuthority("manage_notifications")
                        // System mail holds SMTP credentials: ADMIN role only (DEC-SYSTEM-MAIL-001).
                        .requestMatchers("/api/v1/admin/mail/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/admin/audit/**", "/api/v1/admin/logs", "/api/v1/admin/logs/**").hasAuthority("view_audit")
                        .requestMatchers("/api/v1/statistics/overview", "/api/v1/statistics/sla")
                                .hasAuthority("view_global_statistics")
                        .requestMatchers("/api/v1/statistics/records").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/users/me/inbox-preferences").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/users/me/inbox-preferences").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/users/me/appearance-preferences").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/users/me/appearance-preferences").authenticated()
                        // DEC-USER-PROFILE-001: everyone edits only their own profile and sees colleagues' pictures.
                        .requestMatchers("/api/v1/users/me/profile", "/api/v1/users/me/profile/picture").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/users/*/picture").authenticated()
                        // DEC-ROUTING-RULES-001: personal "away until" read by round-robin routing.
                        .requestMatchers(HttpMethod.GET, "/api/v1/users/me/away").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/users/me/away").authenticated()
                        // DEC-WEB-PUSH-001: each person manages their own browser subscriptions and preferences.
                        .requestMatchers("/api/v1/users/me/push", "/api/v1/users/me/push/**").authenticated()
                        .requestMatchers(HttpMethod.POST,"/api/v1/messages/*/mutations", "/api/v1/messages/*/mutations/*/retry").authenticated()
                        // DEC-SAVED-REPLIES-001: personal replies for everyone; the service restricts TEAM writes to ADMIN.
                        .requestMatchers("/api/v1/saved-replies", "/api/v1/saved-replies/**").authenticated()
                        // DEC-AI-GEMINI-001 / DEC-TRANSLATION-001: settings for administrators, on-click help for everyone.
                        .requestMatchers("/api/v1/admin/ai/settings").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/ai/status", "/api/v1/cases/ai-insights",
                                "/api/v1/cases/*/translations").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/cases/*/ai/summary", "/api/v1/cases/*/ai/reply-suggestion",
                                "/api/v1/messages/*/translation", "/api/v1/messages/*/translation-origin",
                                "/api/v1/translations/preview").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/customers/*/note").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/customers/*/note").authenticated()
                        .anyRequest().denyAll())
                .logout(logout -> logout
                        .logoutUrl("/api/v1/auth/logout")
                        .invalidateHttpSession(true)
                        .clearAuthentication(true)
                        .addLogoutHandler((request, response, authentication) -> signIns.signedOut(authentication))
                        .deleteCookies("USI_SESSION")
                        .logoutSuccessHandler(
                                new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
                .addFilterAfter(csrfCookieExposureFilter, CsrfFilter.class)
                .addFilterAfter(sessionUserRefreshFilter, AnonymousAuthenticationFilter.class)
                .addFilterAfter(new ApiRequestBudgetFilter(requestsPerMinute, problems, mapper, System::nanoTime),
                        SessionUserRefreshFilter.class)
                .addFilterAfter(new RequestLogFilter(appLog), SessionUserRefreshFilter.class)
                .addFilterBefore(correlationIdFilter, CsrfFilter.class)
                .addFilterBefore(new RequestBodyLimitFilter(problems, mapper), CsrfFilter.class)
                .build();
    }

    /**
     * Suppresses Spring Boot's generated development password. Authentication
     * is performed by the canonical identity repository, not an in-memory user.
     */
    @Bean
    UserDetailsService bootstrapUserDetailsService() {
        return new InMemoryUserDetailsManager();
    }
}
