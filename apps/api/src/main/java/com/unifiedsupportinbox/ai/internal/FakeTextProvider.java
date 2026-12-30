package com.unifiedsupportinbox.ai.internal;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Deterministic stand-in for tests, CI and demos: no network, no key, recognisable "(atrapa)" output. */
final class FakeTextProvider implements AiTextProvider {

    private static final Pattern URGENT = Pattern.compile(
            "awari|nie dzia|nic nie|pilne|outage|is down|not working|urgent|asap", Pattern.CASE_INSENSITIVE);

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public String displayName() {
        return "Atrapa (testy)";
    }

    @Override
    public Answer generate(Request request) {
        String text = text(request);
        return new Answer(text, (request.instruction().length() + request.input().length()) / 4, text.length() / 4);
    }

    private static String text(Request request) {
        return switch (request.task()) {
            case SUMMARY -> "• (atrapa) Rozmowa ma " + request.input().lines().filter(line -> line.contains(": ")).count()
                    + " wiadomości.\n• Ostatnia: " + lastLine(request.input());
            case REPLY_SUGGESTION -> "Dzień dobry, dziękujemy za wiadomość, sprawdzamy to i wrócimy z odpowiedzią. (atrapa)";
            case CLASSIFICATION -> classification(request.input(), request.topics());
            case TAGGING -> "{\"tag\":\"" + topic(request.input(), request.topics()) + "\"}";
        };
    }

    private static String classification(String input, List<String> topics) {
        return "{\"topic\":\"" + topic(input, topics) + "\",\"urgent\":" + URGENT.matcher(input).find() + "}";
    }

    private static String topic(String input, List<String> topics) {
        String lower = input.toLowerCase(Locale.ROOT);
        return topics.stream().filter(candidate -> lower.contains(candidate.toLowerCase(Locale.ROOT))).findFirst()
                .orElse(topics.isEmpty() ? "" : topics.getLast()).replace("\"", "");
    }

    private static String lastLine(String input) {
        List<String> lines = input.lines().filter(line -> !line.isBlank()).toList();
        String last = lines.isEmpty() ? "" : lines.getLast();
        return last.length() > 120 ? last.substring(0, 120) + "…" : last;
    }
}
