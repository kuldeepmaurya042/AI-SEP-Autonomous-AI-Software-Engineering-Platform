package com.aisep.identity.domain;

import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;
import java.security.InvalidKeyException;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;
import javax.crypto.spec.SecretKeySpec;

/**
 * RFC 6238 time-based one-time passwords: SHA-1, 6 digits, 30-second steps, accepting one step of
 * clock drift either side. Callers pass the last accepted step so a code is never accepted twice.
 */
public final class Totp {

    public static final Duration STEP = Duration.ofSeconds(30);
    private static final int DRIFT_STEPS = 1;

    private final TimeBasedOneTimePasswordGenerator generator;

    public Totp() {
        try {
            this.generator = new TimeBasedOneTimePasswordGenerator(STEP, 6, "HmacSHA1");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("HmacSHA1 is not available", e);
        }
    }

    /** Returns the matched time step, or empty if the code is wrong, reused or malformed. */
    public OptionalLong verify(byte[] secret, String code, Instant now, long lastUsedStep) {
        String digits = code.replace(" ", "");
        if (!digits.matches("\\d{6}")) {
            return OptionalLong.empty();
        }
        int expected = Integer.parseInt(digits);
        long current = now.getEpochSecond() / STEP.getSeconds();
        SecretKeySpec key = new SecretKeySpec(secret, "HmacSHA1");
        for (long step = current - DRIFT_STEPS; step <= current + DRIFT_STEPS; step++) {
            if (step <= lastUsedStep) {
                continue;
            }
            if (generate(key, step) == expected) {
                return OptionalLong.of(step);
            }
        }
        return OptionalLong.empty();
    }

    /** The code for the step containing {@code time}; used by tests and diagnostics. */
    public String codeAt(byte[] secret, Instant time) {
        long step = time.getEpochSecond() / STEP.getSeconds();
        return String.format("%06d", generate(new SecretKeySpec(secret, "HmacSHA1"), step));
    }

    private int generate(SecretKeySpec key, long step) {
        try {
            return generator.generateOneTimePassword(key, Instant.ofEpochSecond(step * STEP.getSeconds()));
        } catch (InvalidKeyException e) {
            throw new IllegalStateException("Invalid TOTP key", e);
        }
    }
}
