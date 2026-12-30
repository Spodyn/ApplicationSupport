package com.unifiedsupportinbox.ai.internal;

import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditActors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * DEC-AI-LIMIT-001: a company's administrator sees the limit but cannot change it. In the owner's own installation a
 * superadmin sets it (the security chain guards {@code /platform/**}); in a company's environment only the server agent
 * does, with its own token.
 */
@RestController
class AiLimitController {

    private final AiUsage usage;

    AiLimitController(AiUsage usage) {
        this.usage = usage;
    }

    @PutMapping("/api/v1/platform/ai-limit")
    LimitView own(Authentication actor, @Valid @RequestBody LimitInput input) {
        return view(usage.limit(AuditActors.type(actor), AuditActors.userId(actor), input.limitCents()));
    }

    @PostMapping("/api/v1/provisioning/ai-limit")
    LimitView provision(@Valid @RequestBody LimitInput input) {
        return view(usage.limit(AuditActorType.SYSTEM, null, input.limitCents()));
    }

    private static LimitView view(AiUsage.Month month) {
        return new LimitView(month.limitCents(), month.costMicroUsd());
    }

    record LimitInput(@NotNull @Min(0) @Max(AiUsage.MAX_LIMIT_CENTS) Integer limitCents) { }
    record LimitView(int limitCents, long costMicroUsd) { }
}
