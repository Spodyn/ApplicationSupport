package com.unifiedsupportinbox.ai.internal;

/** A replaceable machine-translation service (Google Cloud Translation today). Blocking; never inside a transaction. */
interface TranslationProvider {

    boolean configured();

    /** Translates plain text into {@code target}; {@code source} may be null to let the provider detect it. */
    Result translate(String text, String source, String target);

    record Result(String text, String detectedSource) {
    }

    /** The provider refused because of its own quota or billing limit. */
    final class LimitReached extends RuntimeException {
        LimitReached() {
            super("Translation provider limit reached");
        }
    }
}
