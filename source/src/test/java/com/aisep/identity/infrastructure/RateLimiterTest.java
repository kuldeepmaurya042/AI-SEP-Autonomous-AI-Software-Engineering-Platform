package com.aisep.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("FR-AUTH-009")
class RateLimiterTest {

    @Test
    void allowsTheLimitPerKeyThenAnswersWithRetryAfter() {
        RateLimiter limiter = new RateLimiter(Clock.systemUTC());
        for (int i = 0; i < 3; i++) {
            limiter.acquire("ip:1", 3, Duration.ofMinutes(1));
        }
        assertThatThrownBy(() -> limiter.acquire("ip:1", 3, Duration.ofMinutes(1)))
                .isInstanceOfSatisfying(RateLimiter.RateLimited.class, e -> {
                    long retry = Long.parseLong(e.responseHeaders().get("Retry-After"));
                    assertThat(retry).isBetween(1L, 60L);
                    assertThat(e.status().value()).isEqualTo(429);
                });
        limiter.acquire("ip:2", 3, Duration.ofMinutes(1));
    }

    @Test
    void refillsAfterTheWindow() throws InterruptedException {
        RateLimiter limiter = new RateLimiter(Clock.systemUTC());
        limiter.acquire("k", 1, Duration.ofMillis(300));
        assertThatThrownBy(() -> limiter.acquire("k", 1, Duration.ofMillis(300))).isInstanceOf(RateLimiter.RateLimited.class);
        Thread.sleep(400);
        limiter.acquire("k", 1, Duration.ofMillis(300));
    }
}
