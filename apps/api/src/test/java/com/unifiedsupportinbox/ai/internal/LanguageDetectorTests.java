package com.unifiedsupportinbox.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** DEC-TRANSLATION-001: language is recognised locally; weak evidence shows no badge. */
class LanguageDetectorTests {

    @Test
    void recognisesCommonLatinScriptLanguages() {
        assertThat(LanguageDetector.detect("Dzień dobry, mamy problem z logowaniem i nic nie działa od rana.")).isEqualTo("pl");
        assertThat(LanguageDetector.detect("Hello, the export is not working for our team since this morning.")).isEqualTo("en");
        assertThat(LanguageDetector.detect("Hallo, der Export funktioniert nicht und wir haben keine Daten.")).isEqualTo("de");
        assertThat(LanguageDetector.detect("Bonjour, le tableau ne fonctionne pas pour nous depuis ce matin.")).isEqualTo("fr");
        assertThat(LanguageDetector.detect("Hola, el informe no funciona para nuestro equipo desde ayer.")).isEqualTo("es");
    }

    @Test
    void recognisesScriptsAndSeparatesUkrainianFromRussian() {
        assertThat(LanguageDetector.detect("Добрий день, у нас не працює їхній експорт.")).isEqualTo("uk");
        assertThat(LanguageDetector.detect("Здравствуйте, у нас не работает экспорт, ты можешь помочь?")).isEqualTo("ru");
        assertThat(LanguageDetector.detect("こんにちは、エクスポートが動きません")).isEqualTo("ja");
        assertThat(LanguageDetector.detect("Γεια σας, η εξαγωγή δεν λειτουργεί")).isEqualTo("el");
    }

    @Test
    void returnsNothingForShortOrAmbiguousText() {
        assertThat(LanguageDetector.detect("OK")).isNull();
        assertThat(LanguageDetector.detect("ERR-504 https://status.example.test 12:30")).isNull();
        assertThat(LanguageDetector.detect(null)).isNull();
    }
}
