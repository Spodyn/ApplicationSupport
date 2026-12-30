package com.unifiedsupportinbox.ai.internal;

import java.time.Instant;
import java.util.List;

/** A replaceable text model (Gemini today; another vendor later) used for every AI feature. */
interface AiTextProvider {

    /** True when the provider can be called (a key is configured, or it is the fake). */
    boolean configured();

    /** Display name for administrators, e.g. "Google Gemini". */
    String displayName();

    /** Generates text, or JSON when {@code request.json()}; blocking, so never call it inside a database transaction. */
    String generate(Request request);

    enum Task { SUMMARY, REPLY_SUGGESTION, CLASSIFICATION, TAGGING }

    record Request(Task task, String instruction, String input, List<String> topics, boolean json, int maxOutputTokens) {
    }

    /** The free quota is used up; nothing is retried before {@code until}. */
    final class QuotaExhausted extends RuntimeException {
        private final Instant until;

        QuotaExhausted(Instant until) {
            super("AI quota exhausted");
            this.until = until;
        }

        Instant until() {
            return until;
        }
    }

    /** The provider failed with a stable, secret-free code. */
    final class Unavailable extends RuntimeException {
        private final String code;

        Unavailable(String code) {
            super(code);
            this.code = code;
        }

        String code() {
            return code;
        }
    }
}
