package com.aisep.jobs.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.audit.api.AuditQuery;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.api.JobView;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.jobs.spi.RetryableJobException;
import com.aisep.jobs.spi.StepState;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(useMainMethod = UseMainMethod.ALWAYS)
@Import(JobQueueIT.TestHandlers.class)
@Tag("FR-ORC-007")
@Tag("FR-ORC-008")
@Tag("FR-ORC-009")
@Tag("FR-ORC-010")
@Tag("NFR-REL-03")
@Tag("ERR-05")
@Tag("ERR-07")
class JobQueueIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("jobs");

    @DynamicPropertySource
    static void ownDatabaseWithWorkers(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.jobs.workers-enabled", "true");
        TestProperties.register(registry, props);
    }


    static final AtomicInteger FLAKY_CALLS = new AtomicInteger();
    static final Map<UUID, StepState> STEP_SEEN = new ConcurrentHashMap<>();

    @TestConfiguration
    static class TestHandlers {
        @Bean
        JobHandler echoHandler() {
            return handler("test.echo", ctx -> {
                ctx.progress("echo.started", Map.of("attempt", ctx.attempt()));
                return JobOutcome.succeeded(ctx.payloadJson());
            });
        }

        @Bean
        JobHandler flakyHandler() {
            return handler("test.flaky", ctx -> {
                if (FLAKY_CALLS.incrementAndGet() == 1) {
                    throw new RetryableJobException("TRANSIENT", "first attempt fails");
                }
                return JobOutcome.succeeded();
            });
        }

        @Bean
        JobHandler fatalHandler() {
            return handler("test.fatal", ctx -> {
                throw new IllegalStateException("boom with password=hunter2hunter2");
            });
        }

        @Bean
        JobHandler slowHandler() {
            return handler("test.slow", ctx -> {
                long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
                while (System.nanoTime() < deadline) {
                    if (ctx.cancelRequested()) {
                        return JobOutcome.cancelled("stopped on request");
                    }
                    sleep(50);
                }
                return JobOutcome.failed("NOT_CANCELLED", "cancel never arrived");
            });
        }

        @Bean
        JobHandler stepsHandler() {
            return handler("test.steps", ctx -> {
                StepState before = ctx.step("push");
                STEP_SEEN.put(ctx.jobId(), before);
                if (before.status() == StepState.Status.COMPLETED) {
                    return JobOutcome.succeeded("{\"reused\":\"" + before.externalRef() + "\"}");
                }
                ctx.stepStarted("push");
                ctx.stepCompleted("push", "sha-123");
                return JobOutcome.succeeded();
            });
        }

        @Bean
        JobHandler pauseHandler() {
            return handler("test.pause", ctx -> JobOutcome.paused(JobStatus.PAUSED_BUDGET, "budget reached"));
        }

        @Bean
        JobHandler childHandler() {
            return handler("test.child", ctx -> {
                sleep(500);
                return JobOutcome.succeeded("{\"child\":true}");
            });
        }

        /** Starts its child once (journaled), then waits suspended until the child has ended. */
        @Bean
        JobHandler parentHandler(org.springframework.beans.factory.ObjectProvider<JobScheduler> scheduler) {
            return handler("test.parent", ctx -> {
                StepState step = ctx.step("child");
                UUID child;
                if (step.status() == StepState.Status.COMPLETED) {
                    child = UUID.fromString(step.externalRef());
                } else {
                    ctx.stepStarted("child");
                    String type = ctx.payloadJson().contains("slow") ? "test.slow" : "test.child";
                    child = scheduler.getObject().submit(JobRequest.of(type, ConcurrencyClass.SYSTEM, "{}")
                            .withParent(ctx.jobId())).id();
                    ctx.stepCompleted("child", child.toString());
                }
                JobView c = scheduler.getObject().find(child).orElseThrow();
                if (!c.status().isTerminal()) {
                    return JobOutcome.paused(JobStatus.PAUSED_CHILD, "Waiting for " + child);
                }
                return JobOutcome.succeeded("{\"childStatus\":\"" + c.status() + "\"}");
            });
        }

        private static JobHandler handler(String type, java.util.function.Function<JobContext, JobOutcome> body) {
            return new JobHandler() {
                @Override
                public String type() {
                    return type;
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    return body.apply(context);
                }
            };
        }

        private static void sleep(long millis) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Autowired JobScheduler scheduler;
    @Autowired JobWorkerPool pool;
    @Autowired JdbcClient jdbc;
    @Autowired AuditQuery audit;

    private JobView awaitStatus(UUID id, JobStatus status) {
        await().atMost(Duration.ofSeconds(20))
                .until(() -> scheduler.find(id).orElseThrow().status() == status);
        return scheduler.find(id).orElseThrow();
    }

    @Test
    void runsAJobAndRecordsProgressAndAudit() {
        UUID user = UUID.randomUUID();
        JobView job =
                scheduler.submit(
                        JobRequest.of("test.echo", ConcurrencyClass.SYSTEM, "{\"hello\":\"world\"}")
                                .requestedBy(user));

        JobView done = awaitStatus(job.id(), JobStatus.SUCCEEDED);
        assertThat(done.resultJson()).contains("\"hello\"").contains("\"world\"");
        assertThat(done.attempt()).isEqualTo(1);
        await().atMost(Duration.ofSeconds(5)).until(() -> scheduler.events(job.id(), 0).size() == 3);
        assertThat(scheduler.events(job.id(), 0))
                .extracting(e -> e.eventType())
                .as("lifecycle events frame the handler's progress (FR-DSH-003)")
                .containsExactly("job.started", "echo.started", "job.finished");
        assertThat(audit.search(new AuditQuery.Filter(user, null, "JOB_SUBMITTED", null, null), 0, 5)
                        .total())
                .isEqualTo(1);
        await().atMost(Duration.ofSeconds(5))
                .until(() -> audit.search(new AuditQuery.Filter(null, null, "JOB_FINISHED", null, null), 0, 200)
                        .items().stream()
                        .anyMatch(r -> job.id().toString().equals(r.target().get("jobId"))));
    }

    @Test
    void duplicateSubmissionsCreateExactlyOneJob() throws Exception {
        UUID user = UUID.randomUUID();
        JobRequest request =
                JobRequest.of("test.echo", ConcurrencyClass.SYSTEM, "{}")
                        .requestedBy(user)
                        .withIdempotencyKey("same-key");
        ExecutorService threads = Executors.newFixedThreadPool(20);
        List<Future<JobView>> results = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            results.add(threads.submit(() -> scheduler.submit(request)));
        }
        Set<UUID> ids = new HashSet<>();
        for (Future<JobView> result : results) {
            ids.add(result.get().id());
        }
        threads.shutdown();

        assertThat(ids).hasSize(1);
        Long rows =
                jdbc.sql("SELECT count(*) FROM jobs WHERE requested_by = :u AND idempotency_key = 'same-key'")
                        .param("u", user)
                        .query(Long.class)
                        .single();
        assertThat(rows).isEqualTo(1);
    }

    @Test
    void transientFailuresAreRetriedWithBackoff() {
        FLAKY_CALLS.set(0);
        JobView job = scheduler.submit(JobRequest.of("test.flaky", ConcurrencyClass.SYSTEM, "{}"));

        JobView done = awaitStatus(job.id(), JobStatus.SUCCEEDED);
        assertThat(done.attempt()).isEqualTo(2);
        List<String> outcomes =
                jdbc.sql("SELECT outcome FROM job_attempts WHERE job_id = :id ORDER BY attempt")
                        .param("id", job.id())
                        .query(String.class)
                        .list();
        assertThat(outcomes).containsExactly("RETRY_SCHEDULED", "SUCCEEDED");
    }

    @Test
    void unexpectedErrorsFailWithoutRetryAndWithoutLeakingDetails() {
        JobView job = scheduler.submit(JobRequest.of("test.fatal", ConcurrencyClass.SYSTEM, "{}"));

        JobView done = awaitStatus(job.id(), JobStatus.FAILED);
        assertThat(done.attempt()).isEqualTo(1);
        assertThat(done.errorCode()).isEqualTo("HANDLER_ERROR");
        assertThat(done.errorMessage()).doesNotContain("hunter2");
    }

    @Test
    void runningJobStopsWithinSecondsOfCancellation() {
        JobView job = scheduler.submit(JobRequest.of("test.slow", ConcurrencyClass.SYSTEM, "{}"));
        awaitStatus(job.id(), JobStatus.RUNNING);

        long start = System.nanoTime();
        scheduler.requestCancel(job.id(), "user cancelled");
        JobView done = awaitStatus(job.id(), JobStatus.CANCELLED);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        assertThat(done.statusReason()).isEqualTo("stopped on request");
    }

    @Test
    void queuedJobIsCancelledImmediately() {
        JobView job =
                scheduler.submit(
                        JobRequest.of("test.echo", ConcurrencyClass.SYSTEM, "{}")
                                .runAfter(java.time.Instant.now().plusSeconds(3600)));
        scheduler.requestCancel(job.id(), "not needed");

        assertThat(scheduler.find(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void expiredLeaseIsReclaimedAndTheJobRunsAgain() {
        UUID id = UUID.randomUUID();
        jdbc.sql(
                        """
                        INSERT INTO jobs (id, type, concurrency_class, status, run_after, lease_owner,
                                          lease_until, attempt, max_attempts, payload, correlation_id,
                                          created_at, updated_at)
                        VALUES (:id, 'test.echo', 'SYSTEM', 'RUNNING', now(), 'dead-worker',
                                now() - interval '1 minute', 1, 3, '{"n":1}', 'corr-reaper-1', now(), now())
                        """)
                .param("id", id)
                .update();

        assertThat(pool.reapExpiredLeases()).contains(id);
        JobView done = awaitStatus(id, JobStatus.SUCCEEDED);
        assertThat(done.attempt()).isEqualTo(2);
    }

    @Test
    void stepJournalSurvivesAcrossAttempts() {
        JobView first = scheduler.submit(JobRequest.of("test.steps", ConcurrencyClass.SYSTEM, "{}"));
        awaitStatus(first.id(), JobStatus.SUCCEEDED);
        assertThat(STEP_SEEN.get(first.id()).status()).isEqualTo(StepState.Status.NONE);

        // Simulate a crash after the push completed: put the job back to running with an expired lease.
        jdbc.sql(
                        "UPDATE jobs SET status = 'RUNNING', lease_owner = 'dead', lease_until = now() - interval '1 minute'"
                                + " WHERE id = :id")
                .param("id", first.id())
                .update();
        pool.reapExpiredLeases();

        JobView again = awaitStatus(first.id(), JobStatus.SUCCEEDED);
        assertThat(STEP_SEEN.get(first.id()).status()).isEqualTo(StepState.Status.COMPLETED);
        assertThat(again.resultJson()).contains("sha-123");
    }

    @Test
    void pausedJobCanBeResumed() {
        JobView job = scheduler.submit(JobRequest.of("test.pause", ConcurrencyClass.SYSTEM, "{}"));
        JobView paused = awaitStatus(job.id(), JobStatus.PAUSED_BUDGET);
        assertThat(paused.statusReason()).isEqualTo("budget reached");

        scheduler.resume(job.id());
        awaitStatus(job.id(), JobStatus.PAUSED_BUDGET);
        assertThat(scheduler.find(job.id()).orElseThrow().attempt()).isEqualTo(2);
    }

    @Test
    void failedJobCanBeRetriedAsANewLinkedJob() {
        JobView failed = scheduler.submit(JobRequest.of("test.fatal", ConcurrencyClass.SYSTEM, "{\"x\":1}"));
        awaitStatus(failed.id(), JobStatus.FAILED);

        JobView retry = scheduler.retry(failed.id(), "retry-1");
        assertThat(retry.id()).isNotEqualTo(failed.id());
        assertThat(retry.parentJobId()).isEqualTo(failed.id());
        assertThat(scheduler.retry(failed.id(), "retry-1").id()).isEqualTo(retry.id());
    }

    @Test
    void aParentWaitsSuspendedForItsChildAndResumesWhenItEnds() {
        JobView parent = scheduler.submit(JobRequest.of("test.parent", ConcurrencyClass.SYSTEM, "{}"));
        JobView done = awaitStatus(parent.id(), JobStatus.SUCCEEDED);
        assertThat(done.resultJson()).contains("SUCCEEDED");
        assertThat(jdbc.sql("SELECT outcome FROM job_attempts WHERE job_id = :id ORDER BY attempt").param("id", parent.id())
                .query(String.class).list()).containsExactly("PAUSED_CHILD", "SUCCEEDED");
        assertThat(done.maxAttempts()).as("waiting is not a used-up attempt").isEqualTo(parent.maxAttempts() + 1);
    }

    @Test
    void cancellingASuspendedParentCancelsItsChildren() {
        JobView parent = scheduler.submit(JobRequest.of("test.parent", ConcurrencyClass.SYSTEM, "{\"slow\":true}"));
        awaitStatus(parent.id(), JobStatus.PAUSED_CHILD);
        UUID child = jdbc.sql("SELECT id FROM jobs WHERE parent_job_id = :p").param("p", parent.id()).query(UUID.class).single();
        scheduler.requestCancel(parent.id(), "user stop");
        assertThat(scheduler.find(parent.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
        await().atMost(Duration.ofSeconds(20)).until(() -> scheduler.find(child).orElseThrow().status() == JobStatus.CANCELLED);
    }
}
