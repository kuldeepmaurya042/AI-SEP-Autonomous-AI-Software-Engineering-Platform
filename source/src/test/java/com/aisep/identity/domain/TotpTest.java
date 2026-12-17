package com.aisep.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("FR-AUTH-013")
class TotpTest {

    /** RFC 6238 appendix B test secret for SHA-1. */
    private static final byte[] SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    private final Totp totp = new Totp();

    @Test
    void matchesTheRfc6238ReferenceValues() {
        assertThat(totp.codeAt(SECRET, Instant.ofEpochSecond(59))).isEqualTo("287082");
        assertThat(totp.codeAt(SECRET, Instant.ofEpochSecond(1111111109))).isEqualTo("081804");
        assertThat(totp.codeAt(SECRET, Instant.ofEpochSecond(2000000000))).isEqualTo("279037");
    }

    @Test
    void acceptsOneStepOfDriftAndNeverTheSameStepTwice() {
        Instant now = Instant.ofEpochSecond(1_700_000_000);
        long step = now.getEpochSecond() / 30;
        String previous = totp.codeAt(SECRET, now.minusSeconds(30));
        String tooOld = totp.codeAt(SECRET, now.minusSeconds(90));

        assertThat(totp.verify(SECRET, previous, now, 0)).hasValue(step - 1);
        assertThat(totp.verify(SECRET, previous, now, step - 1)).isEmpty();
        assertThat(totp.verify(SECRET, tooOld, now, 0)).isEmpty();
        assertThat(totp.verify(SECRET, "12345", now, 0)).isEmpty();
        assertThat(totp.verify(SECRET, "abcdef", now, 0)).isEmpty();
    }

    @Test
    void base32MatchesRfc4648() {
        assertThat(Base32.encode("foobar".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MZXW6YTBOI");
        assertThat(Base32.encode("f".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MY");
    }
}
