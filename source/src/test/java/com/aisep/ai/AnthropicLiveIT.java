package com.aisep.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.aisep.ai.api.AIProvider;
import com.aisep.ai.api.AiContent;
import com.aisep.ai.api.AiRequest;
import com.aisep.ai.api.AiStopReason;
import com.aisep.ai.api.AiTurnResult;
import com.aisep.ai.infrastructure.AiProperties;
import com.aisep.ai.infrastructure.ClaudeAIProvider;
import com.aisep.ai.infrastructure.OrgRateLimiter;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live smoke test against the real Anthropic API (FR-AI-020). Runs only when
 * {@code AISEP_ANTHROPIC_API_KEY} and {@code AISEP_ANTHROPIC_TEST_MODEL} are set; otherwise it is
 * skipped and the evidence states NOT_LIVE_VERIFIED.
 */
@Tag("FR-AI-020")
class AnthropicLiveIT {

    @Test
    void oneShortTurnAndAModelCheckAgainstTheRealApi() {
        String key = System.getenv("AISEP_ANTHROPIC_API_KEY");
        String model = System.getenv("AISEP_ANTHROPIC_TEST_MODEL");
        assumeTrue(key != null && !key.isBlank() && model != null && !model.isBlank(),
                "NOT_LIVE_VERIFIED: AISEP_ANTHROPIC_API_KEY and AISEP_ANTHROPIC_TEST_MODEL are not set");
        AiProperties props = new AiProperties(key, "https://api.anthropic.com", Duration.ofMinutes(2), 0,
                Duration.ofSeconds(1), Duration.ofSeconds(10), 5, 10_000, Duration.ofMinutes(5), 3);
        ClaudeAIProvider provider = new ClaudeAIProvider(props, new OrgRateLimiter(props, Clock.systemUTC()),
                JsonMapper.builder().build());
        AIProvider.ModelCheck check = provider.validateModel(model);
        assertThat(check.valid()).isTrue();
        AiTurnResult result = provider.converse(new AiRequest(model, List.of(new AiContent.Text("Answer with one word.")),
                List.of(AiContent.Message.user("Say OK.")), List.of(), 16, Duration.ofMinutes(1), "live-smoke"), e -> {},
                () -> false);
        assertThat(result.stopReason()).isIn(AiStopReason.END_TURN, AiStopReason.MAX_TOKENS);
        assertThat(result.usage().inputTokens()).isPositive();
        assertThat(result.usage().outputTokens()).isPositive();
    }
}
