package com.aisep.audit.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditQuery;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.shared.PageResult;
import com.aisep.testsupport.IntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

@Tag("FR-AUD-001")
@Tag("FR-AUD-002")
@Tag("FR-AUD-003")
@Tag("FR-AUD-004")
class AuditLogIT extends IntegrationTest {

    @Autowired AuditRecorder recorder;
    @Autowired AuditQuery query;
    @Autowired JdbcClient jdbc;

    @Test
    void recordsAreSearchableNewestFirst() {
        UUID actor = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        recorder.recordIndependently(
                AuditEvent.byUser(actor, "TEST_FIRST", project, Map.of("k", "v1"), AuditEvent.Outcome.SUCCESS));
        recorder.recordIndependently(
                AuditEvent.byUser(actor, "TEST_SECOND", project, Map.of("k", "v2"), AuditEvent.Outcome.DENIED));

        PageResult<AuditQuery.AuditRecord> page =
                query.search(new AuditQuery.Filter(actor, null, null, null, null), 0, 10);

        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).extracting(AuditQuery.AuditRecord::eventType)
                .containsExactly("TEST_SECOND", "TEST_FIRST");
        assertThat(page.items().getFirst().target()).containsEntry("k", "v2");
        assertThat(page.items().getFirst().outcome()).isEqualTo("DENIED");
        assertThat(page.items().getFirst().projectId()).isEqualTo(project);
        assertThat(query.search(new AuditQuery.Filter(null, null, "TEST_FIRST", null, null), 0, 10)
                        .items())
                .isNotEmpty()
                .allMatch(r -> r.eventType().equals("TEST_FIRST"));
    }

    @Test
    void concurrentWritersProduceOneIntactChain() throws Exception {
        UUID actor = UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            int n = i;
            futures.add(
                    pool.submit(
                            () ->
                                    recorder.recordIndependently(
                                            AuditEvent.byUser(
                                                    actor,
                                                    "TEST_CONCURRENT",
                                                    null,
                                                    Map.of("n", n),
                                                    AuditEvent.Outcome.SUCCESS))));
        }
        for (Future<?> future : futures) {
            future.get();
        }
        pool.shutdown();

        AuditQuery.VerificationResult result = query.verifyChain();
        assertThat(result.intact()).isTrue();
        assertThat(result.recordsChecked()).isGreaterThanOrEqualTo(50);
        Long gaps =
                jdbc.sql("SELECT max(seq) - count(*) FROM audit_log").query(Long.class).single();
        assertThat(gaps).isZero();
    }

    @Test
    void applicationRoleCannotRewriteHistory() {
        recorder.recordIndependently(
                AuditEvent.bySystem("TEST_IMMUTABLE", null, Map.of(), AuditEvent.Outcome.SUCCESS));

        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET outcome = 'FAILURE'").update())
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log").update())
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE audit_log").update())
                .isInstanceOf(DataAccessException.class);
    }
}
