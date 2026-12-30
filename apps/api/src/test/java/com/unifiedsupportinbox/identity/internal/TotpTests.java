package com.unifiedsupportinbox.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class TotpTests {
    private static final byte[] RFC_VECTOR = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test void codesMatchThePublishedRfc6238Vectors() {
        assertThat(Totp.code(RFC_VECTOR, Totp.step(Instant.ofEpochSecond(59)))).isEqualTo("287082");
        assertThat(Totp.code(RFC_VECTOR, Totp.step(Instant.ofEpochSecond(1111111109)))).isEqualTo("081804");
        assertThat(Totp.code(RFC_VECTOR, Totp.step(Instant.ofEpochSecond(20000000000L)))).isEqualTo("353130");
        assertThat(Totp.base32(RFC_VECTOR)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    }

    @Test void oneStepOfDriftIsAcceptedAndAUsedOrOlderCodeIsNot() {
        Instant now = Instant.ofEpochSecond(1_000_000_000);
        long step = Totp.step(now);
        assertThat(Totp.matchingStep(RFC_VECTOR, Totp.code(RFC_VECTOR, step - 1), now, 0)).isEqualTo(step - 1);
        assertThat(Totp.matchingStep(RFC_VECTOR, Totp.code(RFC_VECTOR, step), now, step)).isEqualTo(-1);
        assertThat(Totp.matchingStep(RFC_VECTOR, Totp.code(RFC_VECTOR, step - 3), now, 0)).isEqualTo(-1);
        assertThat(Totp.matchingStep(RFC_VECTOR, "", now, 0)).isEqualTo(-1);
    }
}
