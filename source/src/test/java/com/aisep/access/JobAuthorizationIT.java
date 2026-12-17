package com.aisep.access;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.ProjectRole;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.application.UserAdministration;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.api.JobView;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Jobs re-check the requester's rights before they start and at every step; revoking a capability
 * or deactivating the user stops running work with CANCELLED_PERMISSION (BR-04, BR-05, FR-PRM-003,
 * FR-USR-006).
 */
@SpringBootTest(useMainMethod = UseMainMethod.ALWAYS)
@Import({TestPolicies.class, JobAuthorizationIT.Handlers.class})
@Tag("FR-PRM-003") @Tag("FR-USR-006") @Tag("SEC-03")
class JobAuthorizationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("jobauth");
    static final Set<UUID> STARTED = ConcurrentHashMap.newKeySet();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.jobs.workers-enabled", "true");
        TestProperties.register(registry, props);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Handlers {
        /** A developer job that checks access before each of its 100 steps. */
        @Bean
        JobHandler commitHandler() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.commit";
                }

                @Override
                public @Nullable String operation() {
                    return "GIT_COMMIT";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    STARTED.add(context.jobId());
                    for (int step = 0; step < 100; step++) {
                        if (!context.checkAccess()) {
                            return JobOutcome.cancelledForPermission("revoked");
                        }
                        sleep(100);
                    }
                    return JobOutcome.succeeded();
                }
            };
        }

        /** A developer job that never re-checks; the engine must still refuse its result. */
        @Bean
        JobHandler carelessHandler() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.careless";
                }

                @Override
                public @Nullable String operation() {
                    return "GIT_COMMIT";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    STARTED.add(context.jobId());
                    sleep(1500);
                    return JobOutcome.succeeded();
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

    @Autowired JobScheduler jobs;
    @Autowired Capabilities capabilities;
    @Autowired UserAccounts accounts;
    @Autowired UserAdministration administration;

    private UserSummary admin;
    private UserSummary developer;
    private UUID project;

    @BeforeEach
    void setUp() {
        TestPolicies.reset();
        admin = newUser(accounts, Role.ADMIN, false, false);
        developer = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), developer.id(), Capability.DEVELOPER, null);
        project = UUID.randomUUID();
        TestPolicies.member(project, developer.id(), ProjectRole.CONTRIBUTOR);
    }

    @AfterEach
    void tearDown() {
        TestPolicies.reset();
    }

    private JobView submit(String type) {
        return jobs.submit(JobRequest.of(type, ConcurrencyClass.GIT, "{}").forProject(project).requestedBy(developer.id()));
    }

    private JobStatus awaitFinal(UUID jobId) {
        await().atMost(Duration.ofSeconds(20)).until(() -> jobs.find(jobId).orElseThrow().status().isTerminal());
        return jobs.find(jobId).orElseThrow().status();
    }

    private void awaitRunning(UUID jobId) {
        await().atMost(Duration.ofSeconds(10)).until(() -> STARTED.contains(jobId));
    }

    @Test
    void anAuthorizedJobRunsToCompletion() {
        TestPolicies.member(project, developer.id(), ProjectRole.CONTRIBUTOR);
        JobView job = jobs.submit(JobRequest.of("test.careless", ConcurrencyClass.GIT, "{}").forProject(project)
                .requestedBy(developer.id()));
        assertThat(awaitFinal(job.id())).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void revokingTheCapabilityStopsARunningJob() {
        JobView job = submit("test.commit");
        awaitRunning(job.id());
        long before = System.nanoTime();
        capabilities.revoke(admin.id(), developer.id(), Capability.DEVELOPER, "test revocation");
        assertThat(awaitFinal(job.id())).isEqualTo(JobStatus.CANCELLED_PERMISSION);
        assertThat(Duration.ofNanos(System.nanoTime() - before)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void deactivatingTheUserStopsARunningJob() {
        JobView job = submit("test.commit");
        awaitRunning(job.id());
        administration.deactivate(admin.id(), developer.id());
        assertThat(awaitFinal(job.id())).isEqualTo(JobStatus.CANCELLED_PERMISSION);
    }

    @Test
    void aJobWhoseRequesterLacksTheCapabilityNeverStarts() {
        capabilities.revoke(admin.id(), developer.id(), Capability.DEVELOPER, "before start");
        JobView job = submit("test.commit");
        assertThat(awaitFinal(job.id())).isEqualTo(JobStatus.CANCELLED_PERMISSION);
        assertThat(STARTED).doesNotContain(job.id());
    }

    @Test
    void workFinishedAfterARevocationIsNotAccepted() {
        JobView job = submit("test.careless");
        awaitRunning(job.id());
        capabilities.revoke(admin.id(), developer.id(), Capability.DEVELOPER, "mid-run");
        assertThat(awaitFinal(job.id())).isEqualTo(JobStatus.CANCELLED_PERMISSION);
    }

    @Test
    void losingProjectMembershipStopsTheJobAtItsNextStep() {
        JobView job = submit("test.commit");
        awaitRunning(job.id());
        TestPolicies.MEMBERS.clear();
        assertThat(awaitFinal(job.id())).isEqualTo(JobStatus.CANCELLED_PERMISSION);
    }
}
