package com.unifiedsupportinbox.ai.internal;

/** Deterministic translation for tests and CI: "[target] text", no network and no key. */
final class FakeTranslationProvider implements TranslationProvider {

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public Result translate(String text, String source, String target) {
        return new Result("[" + target + "] " + text, source);
    }
}
