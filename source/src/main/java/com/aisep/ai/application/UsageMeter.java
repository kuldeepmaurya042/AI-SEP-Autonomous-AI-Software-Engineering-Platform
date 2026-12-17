package com.aisep.ai.application;

import com.aisep.ai.api.AiCall;
import com.aisep.ai.api.AiUsage;
import com.aisep.ai.infrastructure.JdbcAiStore;
import com.aisep.ai.infrastructure.JdbcAiStore.PriceRow;
import com.aisep.ai.infrastructure.JdbcAiStore.UsageRow;
import com.aisep.shared.Ids;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** One usage record per provider call that reported usage, priced at the rate in force (FR-AIU-001, -002). */
@Component
class UsageMeter {

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    private final JdbcAiStore store;
    private final Clock clock;

    private final MeterRegistry meters;

    UsageMeter(JdbcAiStore store, Clock clock, MeterRegistry meters) {
        this.store = store;
        this.clock = clock;
        this.meters = meters;
    }

    static BigDecimal cost(AiUsage u, PriceRow p) {
        BigDecimal total = p.inputPerMtok().multiply(BigDecimal.valueOf(u.inputTokens()))
                .add(p.outputPerMtok().multiply(BigDecimal.valueOf(u.outputTokens())))
                .add(p.cacheWritePerMtok().multiply(BigDecimal.valueOf(u.cacheWriteTokens())))
                .add(p.cacheReadPerMtok().multiply(BigDecimal.valueOf(u.cacheReadTokens())));
        return total.divide(MILLION, 6, RoundingMode.HALF_UP);
    }

    BigDecimal record(AiCall call, String modelId, AiUsage usage, PriceRow price, String outcome,
            @Nullable String requestId) {
        BigDecimal cost = cost(usage, price);
        store.insertUsage(new UsageRow(Ids.newId(), clock.instant(), call.userId(), call.projectId(), call.jobId(),
                call.agent().name(), modelId, usage.inputTokens(), usage.outputTokens(), usage.cacheWriteTokens(),
                usage.cacheReadTokens(), cost, price.currency(), price.id(), requestId, outcome, call.correlationId()));
        // aisep.ai.{requests,tokens,cost} by model and role (NFR-OBS-02, SDD 16).
        String role = call.agent().name().toLowerCase(java.util.Locale.ROOT);
        Counter.builder("aisep.ai.requests").tag("model", modelId).tag("role", role).tag("outcome", outcome)
                .description("AI provider calls").register(meters).increment();
        tokens(modelId, role, "input", usage.inputTokens());
        tokens(modelId, role, "output", usage.outputTokens());
        tokens(modelId, role, "cache_write", usage.cacheWriteTokens());
        tokens(modelId, role, "cache_read", usage.cacheReadTokens());
        Counter.builder("aisep.ai.cost").tag("model", modelId).tag("role", role).tag("currency", price.currency())
                .description("AI cost at the configured prices").register(meters).increment(cost.doubleValue());
        return cost;
    }

    private void tokens(String model, String role, String kind, long count) {
        Counter.builder("aisep.ai.tokens").tag("model", model).tag("role", role).tag("kind", kind).description("AI tokens")
                .register(meters).increment(count);
    }
}
