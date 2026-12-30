package com.unifiedsupportinbox.audit;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authority {@code view_audit} is required by the security chain. Nothing here can change or delete an entry. */
@RestController
@RequestMapping("/api/v1/admin/logs")
class LogViewController {
    private final LogViewService logs;

    LogViewController(LogViewService logs) {
        this.logs = logs;
    }

    @GetMapping
    LogViewService.Page search(
            @RequestParam(defaultValue = "AUDIT") LogViewService.Kind kind,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) @Size(max = 320) String person,
            @RequestParam(required = false) @Size(max = 128) String action,
            @RequestParam(defaultValue = "false") boolean errorsOnly,
            @RequestParam(required = false) @Size(max = 200) String search,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) @Min(1) @Max(500) Integer limit,
            Authentication actor) {
        return logs.search(new LogViewService.Filters(kind, owner(actor), from, to, text(person), text(action), errorsOnly, text(search)),
                text(cursor), limit);
    }

    @GetMapping("/options")
    LogViewService.Options options(@RequestParam(defaultValue = "AUDIT") LogViewService.Kind kind, Authentication actor) {
        return logs.options(kind, owner(actor));
    }

    private static boolean owner(Authentication actor) {
        return actor.getAuthorities().stream().anyMatch(authority -> "ROLE_SUPERADMIN".equals(authority.getAuthority()));
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
