package com.aisep.audit.infrastructure;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditQuery;
import com.aisep.audit.api.AuditRecorded;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.shared.Correlation;
import com.aisep.shared.PageResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes and reads {@code audit_log}. Inserts take a transaction-scoped advisory lock so records
 * form one strictly sequential chain (SDD 12.3).
 */
@Service
class JdbcAuditLog implements AuditRecorder, AuditQuery {

    /** Arbitrary constant identifying the audit chain lock. */
    static final long AUDIT_LOCK_ID = 7_431_002_917L;

    private static final int VERIFY_BATCH = 1000;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    private final org.springframework.beans.factory.ObjectProvider<AuditRetentionSettings> retentionSettings;

    JdbcAuditLog(JdbcClient jdbc, Clock clock, ApplicationEventPublisher events,
            org.springframework.beans.factory.ObjectProvider<AuditRetentionSettings> retentionSettings) {
        this.retentionSettings = retentionSettings;
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void record(AuditEvent event) {
        append(event);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependently(AuditEvent event) {
        append(event);
    }

    private void append(AuditEvent event) {
        jdbc.sql("SELECT pg_advisory_xact_lock(:id)").param("id", AUDIT_LOCK_ID).query().singleRow();
        record Last(long seq, byte[] hash) {}
        Last last =
                jdbc.sql("SELECT seq, hash FROM audit_log ORDER BY seq DESC LIMIT 1")
                        .query((rs, n) -> new Last(rs.getLong(1), rs.getBytes(2)))
                        .optional()
                        // After the operator archived every record, the chain continues from the newest anchor (DATA-09).
                        .or(() -> jdbc.sql("SELECT seq, hash FROM audit_chain_anchor ORDER BY seq DESC LIMIT 1")
                                .query((rs, n) -> new Last(rs.getLong(1), rs.getBytes(2))).optional())
                        .orElse(new Last(0, AuditChain.GENESIS));
        long seq = last.seq() + 1;
        Instant occurredAt = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        String correlationId = Correlation.currentOrNew();
        String targetJson = AuditChain.canonicalTarget(event.target());
        byte[] hash =
                AuditChain.hash(
                        last.hash(),
                        seq,
                        occurredAt,
                        event.actorId(),
                        event.actorType().name(),
                        event.eventType(),
                        event.projectId(),
                        targetJson,
                        event.outcome().name(),
                        correlationId);
        jdbc.sql(
                        """
                        INSERT INTO audit_log (seq, occurred_at, actor_id, actor_type, event_type,
                                               project_id, target_json, outcome, correlation_id,
                                               prev_hash, hash)
                        VALUES (:seq, :occurredAt, :actorId, :actorType, :eventType, :projectId,
                                :target, :outcome, :correlationId, :prevHash, :hash)
                        """)
                .param("seq", seq)
                .param("occurredAt", Timestamp.from(occurredAt))
                .param("actorId", event.actorId())
                .param("actorType", event.actorType().name())
                .param("eventType", event.eventType())
                .param("projectId", event.projectId())
                .param("target", targetJson)
                .param("outcome", event.outcome().name())
                .param("correlationId", correlationId)
                .param("prevHash", last.hash())
                .param("hash", hash)
                .update();
        events.publishEvent(new AuditRecorded(seq, occurredAt, event));
    }

    @Override
    @Transactional(readOnly = true)
    public long count(java.util.Collection<String> eventTypes, AuditEvent.@Nullable Outcome outcome, Instant since) {
        if (eventTypes.isEmpty()) {
            return 0;
        }
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type IN (:t) AND occurred_at >= :since"
                        + (outcome == null ? "" : " AND outcome = :o"))
                .param("t", eventTypes).param("since", Timestamp.from(since)).param("o", outcome == null ? null : outcome.name())
                .query(Long.class).single();
    }

    @Override
    @Transactional(readOnly = true)
    public long countOutcome(AuditEvent.Outcome outcome, Instant since) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE outcome = :o AND occurred_at >= :since")
                .param("o", outcome.name()).param("since", Timestamp.from(since)).query(Long.class).single();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AuditRecord> search(Filter filter, int page, int size) {
        int pageSize = PageResult.clampSize(size);
        int pageNumber = Math.max(page, 0);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        Map<String, Object> params = new HashMap<>();
        if (filter.actorId() != null) {
            where.append(" AND actor_id = :actorId");
            params.put("actorId", filter.actorId());
        }
        if (filter.projectId() != null) {
            where.append(" AND project_id = :projectId");
            params.put("projectId", filter.projectId());
        }
        if (filter.eventType() != null) {
            where.append(" AND event_type = :eventType");
            params.put("eventType", filter.eventType());
        }
        if (filter.from() != null) {
            where.append(" AND occurred_at >= :from");
            params.put("from", Timestamp.from(filter.from()));
        }
        if (filter.to() != null) {
            where.append(" AND occurred_at < :to");
            params.put("to", Timestamp.from(filter.to()));
        }
        long total =
                jdbc.sql("SELECT count(*) FROM audit_log" + where)
                        .params(params)
                        .query(Long.class)
                        .single();
        params.put("limit", pageSize);
        params.put("offset", (long) pageNumber * pageSize);
        List<AuditRecord> items =
                jdbc.sql(
                                "SELECT * FROM audit_log"
                                        + where
                                        + " ORDER BY seq DESC LIMIT :limit OFFSET :offset")
                        .params(params)
                        .query((rs, n) -> toRecord(rs))
                        .list();
        return new PageResult<>(items, pageNumber, pageSize, total);
    }

    @Override
    @Transactional(readOnly = true)
    public VerificationResult verifyChain() {
        byte[] expectedPrev = AuditChain.GENESIS;
        long expectedSeq = 1;
        long checked = 0;
        long afterSeq = 0;
        // After an operator archive (DATA-09) the chain continues from the newest anchor.
        Long archivedThrough = null;
        java.util.Optional<Object[]> anchor = jdbc.sql("SELECT seq, hash FROM audit_chain_anchor ORDER BY seq DESC LIMIT 1")
                .query((rs, n) -> new Object[] {rs.getLong("seq"), rs.getBytes("hash")}).optional();
        if (anchor.isPresent()) {
            archivedThrough = (Long) anchor.get()[0];
            expectedSeq = archivedThrough + 1;
            afterSeq = archivedThrough;
            expectedPrev = (byte[]) anchor.get()[1];
            long older = jdbc.sql("SELECT coalesce(min(seq), 0) FROM audit_log").query(Long.class).single();
            if (older != 0 && older <= archivedThrough) {
                return new VerificationResult(false, 0, older, archivedThrough);
            }
        }
        while (true) {
            List<StoredRow> batch =
                    jdbc.sql(
                                    "SELECT * FROM audit_log WHERE seq > :after ORDER BY seq LIMIT :limit")
                            .param("after", afterSeq)
                            .param("limit", VERIFY_BATCH)
                            .query((rs, n) -> StoredRow.from(rs))
                            .list();
            if (batch.isEmpty()) {
                return new VerificationResult(true, checked, null, archivedThrough);
            }
            for (StoredRow row : batch) {
                byte[] recomputed =
                        AuditChain.hash(
                                expectedPrev,
                                row.seq(),
                                row.occurredAt(),
                                row.actorId(),
                                row.actorType(),
                                row.eventType(),
                                row.projectId(),
                                row.targetJson(),
                                row.outcome(),
                                row.correlationId());
                if (row.seq() != expectedSeq
                        || !Arrays.equals(row.prevHash(), expectedPrev)
                        || !Arrays.equals(row.hash(), recomputed)) {
                    return new VerificationResult(false, checked, row.seq(), archivedThrough);
                }
                checked++;
                expectedSeq++;
                expectedPrev = row.hash();
                afterSeq = row.seq();
            }
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Retention retention() {
        AuditRetentionSettings settings = retentionSettings.getIfAvailable();
        int days = settings == null ? 0 : settings.retentionDays();
        long past = days == 0 ? 0 : jdbc.sql("SELECT count(*) FROM audit_log WHERE occurred_at < :cut")
                .param("cut", java.sql.Timestamp.from(clock.instant().minus(java.time.Duration.ofDays(days)))).query(Long.class).single();
        java.time.Instant oldest = jdbc.sql("SELECT min(occurred_at) FROM audit_log").query(java.sql.Timestamp.class).optional()
                .map(java.sql.Timestamp::toInstant).orElse(null);
        List<Archive> archives = jdbc.sql("""
                SELECT first_seq, seq, records, oldest_at, newest_at, archive_name, archive_sha256, archived_at
                  FROM audit_chain_anchor ORDER BY seq
                """).query((rs, n) -> new Archive(rs.getLong("first_seq"), rs.getLong("seq"), rs.getLong("records"),
                        rs.getTimestamp("oldest_at").toInstant(), rs.getTimestamp("newest_at").toInstant(), rs.getString("archive_name"),
                        rs.getString("archive_sha256"), rs.getTimestamp("archived_at").toInstant())).list();
        return new Retention(days, past, oldest, archives);
    }

    private static AuditRecord toRecord(ResultSet rs) throws SQLException {
        StoredRow row = StoredRow.from(rs);
        return new AuditRecord(
                row.seq(),
                row.occurredAt(),
                row.actorId(),
                row.actorType(),
                row.eventType(),
                row.projectId(),
                AuditChain.parseTarget(row.targetJson()),
                row.outcome(),
                row.correlationId());
    }

    private record StoredRow(
            long seq,
            Instant occurredAt,
            @Nullable UUID actorId,
            String actorType,
            String eventType,
            @Nullable UUID projectId,
            String targetJson,
            String outcome,
            String correlationId,
            byte[] prevHash,
            byte[] hash) {

        static StoredRow from(ResultSet rs) throws SQLException {
            return new StoredRow(
                    rs.getLong("seq"),
                    rs.getTimestamp("occurred_at").toInstant(),
                    rs.getObject("actor_id", UUID.class),
                    rs.getString("actor_type"),
                    rs.getString("event_type"),
                    rs.getObject("project_id", UUID.class),
                    rs.getString("target_json"),
                    rs.getString("outcome"),
                    rs.getString("correlation_id"),
                    rs.getBytes("prev_hash"),
                    rs.getBytes("hash"));
        }
    }
}
