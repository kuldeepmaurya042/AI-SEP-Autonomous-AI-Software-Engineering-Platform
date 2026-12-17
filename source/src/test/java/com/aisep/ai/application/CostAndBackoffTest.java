package com.aisep.ai.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.ai.api.AiUsage;
import com.aisep.ai.infrastructure.AiProperties;
import com.aisep.ai.infrastructure.JdbcAiStore.PriceRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Cost arithmetic (FR-AIU-001) and the retry delay (FR-AI-011). */
class CostAndBackoffTest {

    private static PriceRow price(String in, String out, String cw, String cr) {
        return new PriceRow(UUID.randomUUID(), "m", "USD", new BigDecimal(in), new BigDecimal(out), new BigDecimal(cw),
                new BigDecimal(cr), Instant.EPOCH, UUID.randomUUID(), Instant.EPOCH);
    }

    @Test
    @Tag("FR-AIU-001")
    void costIsTokensTimesThePricePerMillion() {
        assertThat(UsageMeter.cost(new AiUsage(1_000_000, 0, 0, 0), price("3", "15", "3.75", "0.3")))
                .isEqualByComparingTo("3");
        assertThat(UsageMeter.cost(new AiUsage(25, 15, 10, 5), price("3", "15", "3.75", "0.3")))
                .isEqualByComparingTo("0.000339");
        assertThat(UsageMeter.cost(new AiUsage(1, 0, 0, 0), price("0.4", "0", "0", "0")))
                .as("rounded half up to 6 decimals").isEqualByComparingTo("0.000000");
        assertThat(UsageMeter.cost(AiUsage.ZERO, price("3", "15", "3.75", "0.3"))).isEqualByComparingTo("0");
    }

    @Test
    @Tag("FR-AI-011")
    void backoffGrowsExponentiallyWithJitterUpToTheCapAndHonoursRetryAfter() {
        AiProperties props = new AiProperties(null, "https://api.anthropic.com", Duration.ofMinutes(1), 4,
                Duration.ofSeconds(2), Duration.ofSeconds(60), 50, 1000, Duration.ofMinutes(30), 3);
        AiGatewayService gateway = new AiGatewayService(null, null, null, null, null, null, null, props, null, null, null);
        for (int i = 0; i < 50; i++) {
            assertThat(gateway.backoff(1, null)).isBetween(Duration.ofSeconds(1), Duration.ofSeconds(2));
            assertThat(gateway.backoff(3, null)).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(8));
            assertThat(gateway.backoff(10, null)).isBetween(Duration.ofSeconds(30), Duration.ofSeconds(60));
            assertThat(gateway.backoff(1, Duration.ofSeconds(20))).isEqualTo(Duration.ofSeconds(20));
        }
    }
}
