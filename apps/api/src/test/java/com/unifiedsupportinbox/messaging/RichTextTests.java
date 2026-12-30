package com.unifiedsupportinbox.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.messaging.RichText.Span;
import com.unifiedsupportinbox.messaging.RichText.Style;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class RichTextTests {

    /** The web application runs the same vectors, so both readers agree on the stored form. */
    @TestFactory
    List<DynamicTest> sharedVectors() throws Exception {
        var tests = new ArrayList<DynamicTest>();
        try (var input = getClass().getResourceAsStream("/rich-text-vectors.json")) {
            for (JsonNode vector : new ObjectMapper().readTree(input)) {
                tests.add(DynamicTest.dynamicTest(vector.path("name").asText(), () -> {
                    String markdown = vector.path("markdown").asText();
                    var expected = new ArrayList<Span>();
                    vector.path("spans").forEach(span -> expected.add(new Span(span.path(0).asInt(), span.path(1).asInt(),
                            Style.valueOf(span.path(2).asText()), span.path(3).asText(null))));
                    RichText parsed = RichText.parse(markdown);
                    assertThat(parsed.text()).isEqualTo(vector.path("text").asText());
                    assertThat(parsed.spans()).containsExactlyInAnyOrderElementsOf(expected);
                    var body = parsed.body();
                    if (expected.isEmpty()) {
                        assertThat(body).isEqualTo(new RichText.Body(parsed.text(), MessageBodyFormat.PLAIN_TEXT));
                    } else {
                        assertThat(body.text()).isEqualTo(vector.path("canonical").asText(markdown));
                        assertThat(RichText.parse(body.text()).text()).isEqualTo(parsed.text());
                        assertThat(RichText.parse(body.text()).spans()).containsExactlyInAnyOrderElementsOf(parsed.spans());
                    }
                }));
            }
        }
        return tests;
    }

    @Test
    void plainTextWithWrittenAddressStaysPlain() {
        var text = new RichText("see https://example.test/a now", List.of(new Span(4, 26, Style.LINK, "https://example.test/a")));
        assertThat(text.body()).isEqualTo(new RichText.Body("see https://example.test/a now", MessageBodyFormat.PLAIN_TEXT));
    }

    @Test
    void overlappingRangesBecomeProperlyNestedMarkers() {
        var text = new RichText("one two three", List.of(new Span(0, 7, Style.BOLD), new Span(4, 13, Style.STRIKE)));
        assertThat(RichText.parse(text.body().text()).text()).isEqualTo("one two three");
        assertThat(RichText.parse(text.body().text()).spans()).anyMatch(span -> span.style() == Style.BOLD)
                .anyMatch(span -> span.style() == Style.STRIKE);
    }

    @Test
    void quotedMessagePrecedesTheAnswer() {
        assertThat(RichText.plain("yes").quoting("Ada", "is it\nready?").body())
                .isEqualTo(new RichText.Body("> **Ada**\n> is it\n> ready?\nyes", MessageBodyFormat.MARKDOWN));
    }

    @Test
    void hostileInputIsReadInReasonableTime() {
        String markers = "**a _b ~~c `d [e ".repeat(1500);
        long start = System.nanoTime();
        assertThat(RichText.parse(markers).text()).isNotEmpty();
        assertThat(System.nanoTime() - start).isLessThan(2_000_000_000L);
    }
}
