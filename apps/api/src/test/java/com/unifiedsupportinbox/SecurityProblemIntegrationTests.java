package com.unifiedsupportinbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SecurityProblemIntegrationTests {

    @LocalServerPort
    private int port;

    @Test
    void deniedUnauthenticatedRequestUsesTheSharedProblemJsonContract() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/not-yet-implemented"))
                .GET()
                .build();

        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("Content-Type").orElse(""))
                .startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(response.body()).contains("\"code\":\"AUTHENTICATION_REQUIRED\"");
        assertThat(response.body()).contains("\"correlationId\":");
        assertThat(response.body()).doesNotContain("BadCredentialsException");
    }

    @Test
    void apiResponsesCarryTheBrowserHardeningHeaders() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/not-yet-implemented"))
                .GET()
                .build();

        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.headers().firstValue("Content-Security-Policy").orElse(""))
                .contains("default-src 'none'")
                .contains("frame-ancestors 'none'");
        assertThat(response.headers().firstValue("X-Frame-Options")).contains("DENY");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
    }

    @Test
    void onlyThePdfAttachmentRouteMayBeFramedAndOnlyByThisApplication() throws Exception {
        String attachment = "/api/v1/cases/018f0000-0000-7000-8000-000000000001/attachments/018f0000-0000-7000-8000-000000000002";
        assertThat(frameOptions(attachment + "/pdf/umowa%20%C5%BC%C3%B3%C5%82ta.pdf")).containsExactly("401", "SAMEORIGIN");
        assertThat(frameOptions(attachment + "/preview")).containsExactly("401", "DENY");
        assertThat(frameOptions(attachment)).containsExactly("401", "DENY");
        assertThat(frameOptions(attachment + "/pdf/a/b")).containsExactly("401", "DENY");
    }

    private java.util.List<String> frameOptions(String path) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.headers().allValues("X-Frame-Options")).hasSize(1);
        return java.util.List.of(Integer.toString(response.statusCode()),
                response.headers().firstValue("X-Frame-Options").orElse(""));
    }
}
