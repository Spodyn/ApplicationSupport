package com.unifiedsupportinbox.ai.internal;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/** Remembers when the provider said its free quota is used up, so nothing calls it again before the reset. */
@Component
class AiQuotaGuard {

    private final AtomicReference<Instant> exhaustedUntil = new AtomicReference<>(Instant.EPOCH);

    boolean exhausted(Instant now) {
        return now.isBefore(exhaustedUntil.get());
    }

    void exhaustedUntil(Instant until) {
        exhaustedUntil.accumulateAndGet(until, (current, next) -> next.isAfter(current) ? next : current);
    }

    Instant until() {
        return exhaustedUntil.get();
    }

    void reset() {
        exhaustedUntil.set(Instant.EPOCH);
    }
}
