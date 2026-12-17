package com.aisep.ai.application;

import com.aisep.ai.infrastructure.JdbcAiStore;
import com.aisep.identity.spi.UserActivitySource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** AI usage in the administrator's view of a user's activity (FR-USR-010). */
@Component
class AiUsageActivitySource implements UserActivitySource {

    private final JdbcAiStore store;

    AiUsageActivitySource(JdbcAiStore store) {
        this.store = store;
    }

    @Override
    public String key() {
        return "ai-usage";
    }

    @Override
    public String label() {
        return "AI usage";
    }

    @Override
    public List<Item> recent(UUID userId, int limit) {
        return store.usage(Instant.EPOCH, Instant.now().plusSeconds(1), userId, null, limit).stream()
                .map(u -> new Item(u.occurredAt(), u.agentRole() + " on " + u.modelId() + ": " + u.inputTokens() + " in / "
                        + u.outputTokens() + " out tokens, " + u.cost().toPlainString() + " " + u.currency() + " ("
                        + u.outcome().toLowerCase(java.util.Locale.ROOT) + ")", u.projectId(),
                        u.jobId() == null ? null : "job " + u.jobId()))
                .toList();
    }
}
