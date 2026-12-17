package com.aisep.defects.application;

import com.aisep.defects.api.IssueHistory;
import com.aisep.defects.infrastructure.JdbcDefectStore;
import com.aisep.defects.infrastructure.JdbcDefectStore.TransitionRow;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** {@link IssueHistory} over the defects store's append-only {@code issue_transitions}. */
@Component
class IssueHistoryAdapter implements IssueHistory {

    private static final Set<String> KINDS = Set.of("HUMAN", "AGENT", "SYSTEM");

    private final JdbcDefectStore store;
    private final JsonMapper json;
    private final Clock clock;

    IssueHistoryAdapter(JdbcDefectStore store, JsonMapper json, Clock clock) {
        this.store = store;
        this.json = json;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void recordFinding(UUID findingId, UUID projectId, @Nullable String fromStatus, String toStatus,
            @Nullable UUID actorId, String actorKind, @Nullable String agentRole, @Nullable UUID jobId,
            @Nullable UUID agentSessionId, String comment, Map<String, Object> evidence) {
        if (!KINDS.contains(actorKind)) {
            throw new IllegalArgumentException("Unknown actor kind " + actorKind);
        }
        store.insertTransition(new TransitionRow(Ids.newId(), "FINDING", findingId, projectId, fromStatus, toStatus, actorId,
                actorKind, agentRole, jobId, agentSessionId, comment, json.writeValueAsString(evidence), clock.instant()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Entry> findingHistory(UUID findingId) {
        return store.transitions("FINDING", findingId).stream().map(t -> new Entry(t.id(), t.issueType(), t.issueId(),
                t.projectId(), t.fromStatus(), t.toStatus(), t.actorId(), t.actorKind(), t.agentRole(), t.jobId(),
                t.agentSessionId(), t.comment(), json.readValue(t.evidenceJson(), new TypeReference<Map<String, Object>>() {}),
                t.at())).toList();
    }
}
