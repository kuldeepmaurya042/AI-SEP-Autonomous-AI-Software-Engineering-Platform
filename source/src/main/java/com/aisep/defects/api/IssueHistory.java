package com.aisep.defects.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The append-only transition history shared by defects and security findings (FR-DEF-006,
 * FR-SCN-006). Security testing records its findings' transitions here.
 */
public interface IssueHistory {

    record Entry(UUID id, String issueType, UUID issueId, UUID projectId, @Nullable String fromStatus, String toStatus,
            @Nullable UUID actorId, String actorKind, @Nullable String agentRole, @Nullable UUID jobId,
            @Nullable UUID agentSessionId, String comment, Map<String, Object> evidence, Instant at) {}

    /** Records a FINDING transition; {@code actorKind} is HUMAN, AGENT or SYSTEM. */
    void recordFinding(UUID findingId, UUID projectId, @Nullable String fromStatus, String toStatus, @Nullable UUID actorId,
            String actorKind, @Nullable String agentRole, @Nullable UUID jobId, @Nullable UUID agentSessionId, String comment,
            Map<String, Object> evidence);

    List<Entry> findingHistory(UUID findingId);
}
