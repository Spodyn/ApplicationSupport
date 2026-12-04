package com.unifiedsupportinbox.ai.internal;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * DEC-TRANSLATION-001: recognises the language of a customer message on the server, without sending text anywhere.
 * Scripts decide non-Latin languages; Latin-script languages are scored by common function words and distinctive
 * letters. Returns null when the text is too short or the evidence is too weak, so no badge is shown.
 */
final class LanguageDetector {

    private static final Pattern WORD = Pattern.compile("[\\p{L}']+");
    private static final Map<String, Set<String>> STOPWORDS = new LinkedHashMap<>();
    private static final Map<String, String> LETTERS = new HashMap<>();

    static {
        STOPWORDS.put("pl", Set.of("i", "w", "nie", "na", "się", "jest", "to", "że", "z", "do", "jak", "co", "ale", "czy", "mamy",
                "mam", "dzień", "dobry", "proszę", "dziękuję", "już", "tak", "przez", "dla", "od", "po", "jestem", "można", "działa"));
        STOPWORDS.put("en", Set.of("the", "and", "is", "to", "of", "in", "it", "you", "that", "we", "for", "not", "on", "with",
                "this", "are", "have", "can", "please", "hello", "hi", "thanks", "thank", "our", "my", "your", "be", "does", "do", "an"));
        STOPWORDS.put("de", Set.of("der", "die", "das", "und", "ist", "nicht", "ich", "wir", "sie", "es", "mit", "für", "auf",
                "ein", "eine", "zu", "bitte", "danke", "hallo", "haben", "funktioniert", "kann", "den", "dem", "von", "auch"));
        STOPWORDS.put("fr", Set.of("le", "la", "les", "et", "est", "pas", "je", "nous", "vous", "il", "une", "un", "des", "pour",
                "avec", "que", "qui", "merci", "bonjour", "ne", "fonctionne", "sur", "dans", "du", "au", "ce"));
        STOPWORDS.put("es", Set.of("el", "la", "los", "las", "y", "es", "no", "que", "de", "en", "un", "una", "por", "para", "con",
                "hola", "gracias", "funciona", "tenemos", "nuestro", "pero", "se", "del", "al", "lo", "como"));
        STOPWORDS.put("it", Set.of("il", "lo", "la", "gli", "le", "e", "è", "non", "che", "di", "un", "una", "per", "con", "ciao",
                "grazie", "funziona", "abbiamo", "nostro", "ma", "si", "del", "della", "sono", "come"));
        STOPWORDS.put("pt", Set.of("o", "a", "os", "as", "e", "é", "não", "que", "de", "em", "um", "uma", "para", "com", "olá",
                "obrigado", "obrigada", "funciona", "temos", "nosso", "mas", "se", "do", "da", "está", "você"));
        STOPWORDS.put("nl", Set.of("de", "het", "een", "en", "is", "niet", "ik", "wij", "we", "jullie", "met", "voor", "op", "van",
                "dat", "dank", "hallo", "werkt", "hebben", "kunnen", "maar", "ook", "geen", "er", "zijn"));
        STOPWORDS.put("cs", Set.of("a", "v", "ne", "na", "se", "je", "to", "že", "s", "do", "jak", "co", "ale", "jsme", "mám",
                "dobrý", "den", "prosím", "děkuji", "už", "ano", "pro", "od", "nefunguje", "funguje", "není"));
        STOPWORDS.put("sk", Set.of("a", "v", "nie", "na", "sa", "je", "to", "že", "s", "do", "ako", "čo", "ale", "sme", "mám",
                "dobrý", "deň", "prosím", "ďakujem", "už", "áno", "pre", "od", "nefunguje", "funguje"));
        LETTERS.put("ą", "pl"); LETTERS.put("ę", "pl"); LETTERS.put("ł", "pl"); LETTERS.put("ś", "pl"); LETTERS.put("ź", "pl");
        LETTERS.put("ż", "pl"); LETTERS.put("ń", "pl"); LETTERS.put("ć", "pl");
        LETTERS.put("ß", "de"); LETTERS.put("ä", "de"); LETTERS.put("ö", "de"); LETTERS.put("ü", "de");
        LETTERS.put("ř", "cs"); LETTERS.put("ů", "cs"); LETTERS.put("ě", "cs");
        LETTERS.put("ľ", "sk"); LETTERS.put("ĺ", "sk"); LETTERS.put("ŕ", "sk"); LETTERS.put("ô", "sk");
        LETTERS.put("ñ", "es"); LETTERS.put("¿", "es"); LETTERS.put("¡", "es");
        LETTERS.put("ã", "pt"); LETTERS.put("õ", "pt");
        LETTERS.put("œ", "fr"); LETTERS.put("ç", "fr"); LETTERS.put("ê", "fr"); LETTERS.put("è", "fr");
    }

    private LanguageDetector() {
    }

    static String detect(String text) {
        if (text == null) return null;
        String sample = text.length() > 4000 ? text.substring(0, 4000) : text;
        String script = script(sample);
        if (script != null) return script;
        String lower = sample.toLowerCase(Locale.ROOT);
        Map<String, Double> scores = new HashMap<>();
        var words = WORD.matcher(lower);
        int total = 0;
        while (words.find()) {
            String word = words.group();
            total++;
            for (var entry : STOPWORDS.entrySet()) {
                if (entry.getValue().contains(word)) scores.merge(entry.getKey(), 1.0, Double::sum);
            }
        }
        if (total < 3) return null;
        for (int index = 0; index < lower.length(); index++) {
            String language = LETTERS.get(String.valueOf(lower.charAt(index)));
            if (language != null) scores.merge(language, 0.75, Double::sum);
        }
        String best = null;
        double bestScore = 0;
        double second = 0;
        for (var entry : scores.entrySet()) {
            if (entry.getValue() > bestScore) {
                second = bestScore;
                bestScore = entry.getValue();
                best = entry.getKey();
            } else if (entry.getValue() > second) {
                second = entry.getValue();
            }
        }
        // Require real evidence and a clear winner; otherwise show nothing rather than a wrong badge.
        if (bestScore < 2 || bestScore < second * 1.5) return null;
        return best;
    }

    private static String script(String text) {
        int letters = 0;
        Map<String, Integer> counts = new HashMap<>();
        boolean ukrainian = false;
        boolean russian = false;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (!Character.isLetter(codePoint)) continue;
            letters++;
            Character.UnicodeScript unicodeScript = Character.UnicodeScript.of(codePoint);
            String language = switch (unicodeScript) {
                case CYRILLIC -> "cyrillic";
                case GREEK -> "el";
                case ARABIC -> "ar";
                case HEBREW -> "he";
                case HAN -> "zh";
                case HIRAGANA, KATAKANA -> "ja";
                case HANGUL -> "ko";
                case THAI -> "th";
                default -> null;
            };
            if (language == null) continue;
            counts.merge(language, 1, Integer::sum);
            if ("іїєґІЇЄҐ".indexOf(codePoint) >= 0) ukrainian = true;
            if ("ыэъёЫЭЪЁ".indexOf(codePoint) >= 0) russian = true;
        }
        if (letters < 4) return null;
        String dominant = null;
        int max = 0;
        for (var entry : counts.entrySet()) {
            if (entry.getValue() > max) {
                max = entry.getValue();
                dominant = entry.getKey();
            }
        }
        if (dominant == null || max * 2 < letters) return null;
        if (counts.containsKey("ja")) return "ja";
        if ("cyrillic".equals(dominant)) return ukrainian && !russian ? "uk" : russian && !ukrainian ? "ru" : null;
        return dominant;
    }
}
