package com.unifiedsupportinbox.push.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** DEC-WEB-PUSH-001: RFC 8291 encryption and RFC 8292 VAPID, checked against the RFC 8291 Appendix A vector. */
class WebPushCryptoTests {

    private static final String AS_PRIVATE = "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw";
    private static final String AS_PUBLIC = "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8";
    private static final String UA_PUBLIC = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    private static final String AUTH = "BTBZMqHH6r4Tts7J_aSIgg";
    private static final String SALT = "DGv6ra1nlYgDCS1FRnbzlw";
    private static final String HEADER = "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8";
    private static final String CIPHERTEXT = "8pfeW0KbunFT06SuDKoJH9Ql87S1QUrdirN6GcG7sFz1y1sqLgVi1VhjVkHsUoEsbI_0LpXMuGvnzQ";

    @Test
    void encryptsTheRfc8291AppendixAExampleExactly() throws Exception {
        KeyPair asKeys = new KeyPair(WebPushCrypto.publicKey(WebPushCrypto.decode(AS_PUBLIC)), WebPushCrypto.privateKey(WebPushCrypto.decode(AS_PRIVATE)));
        byte[] body = WebPushCrypto.encrypt("When I grow up, I want to be a watermelon".getBytes(StandardCharsets.UTF_8),
                WebPushCrypto.decode(UA_PUBLIC), WebPushCrypto.decode(AUTH), asKeys, WebPushCrypto.decode(SALT));
        byte[] header = WebPushCrypto.decode(HEADER);
        assertThat(Arrays.copyOf(body, header.length)).isEqualTo(header);
        assertThat(Arrays.copyOfRange(body, header.length, body.length)).isEqualTo(WebPushCrypto.decode(CIPHERTEXT));
        assertThat(WebPushCrypto.encode(WebPushCrypto.rawPublic(WebPushCrypto.publicKey(WebPushCrypto.decode(AS_PUBLIC))))).isEqualTo(AS_PUBLIC);
    }

    @Test
    void freshEncryptionUsesANewKeyAndSaltAndRejectsBadKeyMaterial() throws Exception {
        byte[] first = WebPushCrypto.encrypt("{}".getBytes(StandardCharsets.UTF_8), WebPushCrypto.decode(UA_PUBLIC), WebPushCrypto.decode(AUTH));
        byte[] second = WebPushCrypto.encrypt("{}".getBytes(StandardCharsets.UTF_8), WebPushCrypto.decode(UA_PUBLIC), WebPushCrypto.decode(AUTH));
        assertThat(Arrays.copyOf(first, 16)).isNotEqualTo(Arrays.copyOf(second, 16));
        assertThat(first).hasSize(86 + 2 + 1 + 16);
        assertThatThrownBy(() -> WebPushCrypto.encrypt(new byte[1], new byte[64], WebPushCrypto.decode(AUTH)))
                .isInstanceOf(java.security.GeneralSecurityException.class);
        assertThatThrownBy(() -> WebPushCrypto.encrypt(new byte[5000], WebPushCrypto.decode(UA_PUBLIC), WebPushCrypto.decode(AUTH)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void vapidAuthorizationIsAnEs256TokenForThePushServiceOrigin() throws Exception {
        Instant now = Instant.parse("2026-12-04T12:00:00Z");
        String authorization = WebPushCrypto.vapidAuthorization(URI.create("https://fcm.googleapis.com/fcm/send/abc?x=1"),
                "mailto:support@example.test", WebPushCrypto.privateKey(WebPushCrypto.decode(AS_PRIVATE)), AS_PUBLIC, now);
        assertThat(authorization).startsWith("vapid t=").endsWith(", k=" + AS_PUBLIC);
        String token = authorization.substring("vapid t=".length(), authorization.indexOf(", k="));
        String[] parts = token.split("[.]");
        JsonNode claims = JsonMapper.builder().build().readTree(WebPushCrypto.decode(parts[1]));
        assertThat(claims.get("aud").asString()).isEqualTo("https://fcm.googleapis.com");
        assertThat(claims.get("sub").asString()).isEqualTo("mailto:support@example.test");
        assertThat(claims.get("exp").asLong()).isEqualTo(now.getEpochSecond() + 12 * 3600);
        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(WebPushCrypto.publicKey(WebPushCrypto.decode(AS_PUBLIC)));
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(WebPushCrypto.decode(parts[2]))).isTrue();
    }
}
