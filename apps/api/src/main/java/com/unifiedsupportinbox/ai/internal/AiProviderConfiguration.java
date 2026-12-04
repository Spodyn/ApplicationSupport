package com.unifiedsupportinbox.ai.internal;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
class AiProviderConfiguration {

    @Bean
    AiTextProvider aiTextProvider(AiProperties properties, ObjectMapper json) {
        return switch (properties.provider()) {
            case "fake" -> new FakeTextProvider();
            case "none" -> new DisabledTextProvider();
            default -> new GeminiTextProvider(properties, json);
        };
    }

    @Bean
    TranslationProvider translationProvider(AiProperties properties, ObjectMapper json) {
        return switch (properties.translationProvider()) {
            case "fake" -> new FakeTranslationProvider();
            case "none" -> new TranslationProvider() {
                @Override
                public boolean configured() {
                    return false;
                }

                @Override
                public Result translate(String text, String source, String target) {
                    throw new AiTextProvider.Unavailable("TRANSLATION_NOT_CONFIGURED");
                }
            };
            default -> new GoogleTranslationProvider(properties, json);
        };
    }
}
