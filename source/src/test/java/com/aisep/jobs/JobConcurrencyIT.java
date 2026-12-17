package com.aisep.jobs;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Concurrency limits per job class (FR-ORC-011, NFR-CAP-02, NFR-SCL-01): with the build limit at 1,
 * builds run one at a time and the rest wait queued; raising the limit at runtime starts the waiting
 * ones without a restart; other classes are not held back.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(JobConcurrencyIT.Slow.class)
class JobConcurrencyIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("jobconcurrency");
    static final CountDownLatch RELEASE = new CountDownLatch(1);
    static final AtomicInteger RUNNING = new AtomicInteger();
    static final AtomicInteger PEAK = new AtomicInteger();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("aisep.limits.builds", "1");
        // The stand-in build needs no execution host.
        props.put("aisep.execution.hold-jobs-while-unavailable", "false");
        TestProperties.register(registry, props);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Slow {
        @Bean
        JobHandler slowBuild() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.slow-build";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    int now = RUNNING.incrementAndGet();
                    PEAK.accumulateAndGet(now, Math::max);
                    try {
                        RELEASE.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        RUNNING.decrementAndGet();
                    }
                    return JobOutcome.succeeded();
                }
            };
        }

        @Bean
        JobHandler quickSystem() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.quick-system";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    return JobOutcome.succeeded();
                }
            };
        }
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JobScheduler jobs;

    @Test
    @Tag("FR-ORC-011") @Tag("NFR-CAP-02") @Tag("NFR-SCL-01")
    void buildsWaitForTheirConcurrencyLimitAndARaisedLimitAppliesAtOnce() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        TestHttp http = new TestHttp(port);
        assertThat(http.login(admin.username(), PASSWORD).status()).isEqualTo(200);
        List<UUID> builds = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            builds.add(jobs.submit(JobRequest.of("test.slow-build", ConcurrencyClass.BUILD, "{}").requestedBy(admin.id())).id());
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> RUNNING.get() == 1);
        UUID other = jobs.submit(JobRequest.of("test.quick-system", ConcurrencyClass.SYSTEM, "{}").requestedBy(admin.id())).id();
        await().atMost(Duration.ofSeconds(10)).until(() -> jobs.find(other).orElseThrow().status() == JobStatus.SUCCEEDED);
        await().pollDelay(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(3)).until(() -> true);
        assertThat(RUNNING.get()).as("one build at a time").isEqualTo(1);
        assertThat(builds.stream().filter(id -> jobs.find(id).orElseThrow().status() == JobStatus.QUEUED).count())
                .as("the others wait queued").isEqualTo(3);

        JsonNode limits = null;
        for (JsonNode s : http.get("/api/v1/admin/settings").json()) {
            if (s.get("key").asString().equals("limits")) {
                limits = s;
            }
        }
        assertThat(http.put("/api/v1/admin/settings/limits", Map.of("version", limits.get("version").asLong(),
                "values", Map.of("builds", 4))).status()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(10)).until(() -> RUNNING.get() == 4);
        assertThat(PEAK.get()).isEqualTo(4);
        RELEASE.countDown();
        await().atMost(Duration.ofSeconds(15)).until(() -> builds.stream()
                .allMatch(id -> jobs.find(id).orElseThrow().status() == JobStatus.SUCCEEDED));
    }
}
