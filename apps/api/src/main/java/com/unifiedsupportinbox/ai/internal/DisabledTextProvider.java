package com.unifiedsupportinbox.ai.internal;

/** {@code usi.ai.provider=none}: AI features stay unavailable whatever the administrator toggle says. */
final class DisabledTextProvider implements AiTextProvider {

    @Override
    public boolean configured() {
        return false;
    }

    @Override
    public String displayName() {
        return "—";
    }

    @Override
    public String generate(Request request) {
        throw new Unavailable("AI_NOT_CONFIGURED");
    }
}
