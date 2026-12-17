package com.aisep.audit.api;

import java.util.List;

import com.aisep.shared.PageResult;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Read access to the audit log for administrators (FR-AUD-004). */
public interface AuditQuery {

    record Filter(
            @Nullable UUID actorId,
            @Nullable UUID projectId,
            @Nullable String eventType,
            @Nullable Instant from,
            @Nullable Instant to) {}

    record AuditRecord(
            long seq,
            Instant occurredAt,
            @Nullable UUID actorId,
            String actorType,
            String eventType,
            @Nullable UUID projectId,
            Map<String, Object> target,
            String outcome,
            String correlationId) {}

    /**
     * @param archivedThroughSeq when records were archived by the operator (DATA-09), the last archived
     *     sequence number: verification starts from its anchor
     */
    record VerificationResult(boolean intact, long recordsChecked, @Nullable Long firstBrokenSeq, @Nullable Long archivedThroughSeq) {}

    /** One operator archive of old audit records (DATA-09). */
    record Archive(long firstSeq, long lastSeq, long records, java.time.Instant oldestAt, java.time.Instant newestAt, String name,
            String sha256, java.time.Instant archivedAt) {}

    /**
     * Retention (DATA-09): the configured period (0 days: indefinite), how many records are older than
     * it and wait for the operator's archive, and the archives made so far.
     */
    record Retention(int retentionDays, long pastRetention, java.time.@Nullable Instant oldestRecordAt, List<Archive> archives) {}

    Retention retention();

    /** Newest first. */
    PageResult<AuditRecord> search(Filter filter, int page, int size);

    /** Recomputes the hash chain and reports the first record whose hash does not match. */
    VerificationResult verifyChain();

    /** Records of the given types (and outcome, when given) since the instant (admin dashboard, M17). */
    long count(java.util.Collection<String> eventTypes, AuditEvent.@Nullable Outcome outcome, Instant since);

    /** Records with the outcome since the instant, of any type (admin dashboard, M17). */
    long countOutcome(AuditEvent.Outcome outcome, Instant since);
}
