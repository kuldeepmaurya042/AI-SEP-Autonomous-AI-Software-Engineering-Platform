package com.aisep.notification.application;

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
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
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

/** The per-user stream, keep-alives and closing streams whose access was withdrawn (FR-DSH-003, SEC-02). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(EventStreamIT.Jobs.class)
class EventStreamIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("eventstream");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.jobs.workers-enabled", "true");
        TestProperties.register(registry, props);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Jobs {
        @Bean
        JobHandler streamProbe() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.stream-probe";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    context.progress("probe.step", Map.of("n", 1));
                    return JobOutcome.succeeded();
                }
            };
        }
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JobScheduler jobs;
    @Autowired EventHub hub;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    @Test
    @Tag("FR-DSH-003")
    void theUserStreamCarriesOwnJobsOnlyAndKeepsTheConnectionAlive() {
        UserSummary alice = newUser(accounts, Role.USER, false, false);
        UserSummary bob = newUser(accounts, Role.USER, false, false);
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        login(alice).stream("/api/v1/events/stream", lines::add);
        await().atMost(Duration.ofSeconds(5)).until(() -> lines.stream().anyMatch(l -> l.startsWith(":")));
        jobs.submit(JobRequest.of("test.stream-probe", ConcurrencyClass.SYSTEM, "{}").requestedBy(bob.id()));
        UUID mine = jobs.submit(JobRequest.of("test.stream-probe", ConcurrencyClass.SYSTEM, "{}").requestedBy(alice.id())).id();
        await().atMost(Duration.ofSeconds(10)).until(() -> lines.stream().anyMatch(l -> l.contains("job.finished")));
        assertThat(lines).filteredOn(l -> l.startsWith("data:") && l.contains("\"jobId\"")).allMatch(l -> l.contains(mine.toString()));
        // M17: the same stream carries the user's notifications (events named "notification").
        await().atMost(Duration.ofSeconds(10)).until(() -> lines.contains("event:notification"));
        assertThat(lines).anyMatch(l -> l.contains("JOB_SUCCEEDED") && l.contains("Test stream probe finished"));
        assertThat(lines).anyMatch(l -> l.contains("probe.step"));
        int before = lines.size();
        hub.keepAlive();
        await().atMost(Duration.ofSeconds(5)).until(() -> lines.size() > before);
        assertThat(lines.subList(before, lines.size())).anyMatch(l -> l.startsWith(":"));
    }

    @Test
    @Tag("SEC-02")
    void aStreamIsClosedWhenTheUserLosesAccess() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary member = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        String project = o.post("/api/v1/projects", Map.of("name", "Stream " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString();
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", member.id().toString(), "role", "VIEWER"));
        AtomicBoolean closed = new AtomicBoolean();
        login(member).stream("/api/v1/projects/" + project + "/events/stream", l -> {}, () -> closed.set(true));
        await().atMost(Duration.ofSeconds(5)).until(() -> hub.openStreams() >= 1);
        int open = hub.openStreams();
        hub.recheckAccess();
        assertThat(hub.openStreams()).as("still a member").isEqualTo(open);
        assertThat(o.delete("/api/v1/projects/" + project + "/members/" + member.id(), null).status()).isIn(200, 204);
        hub.recheckAccess();
        assertThat(hub.openStreams()).as("closed by the server").isEqualTo(open - 1);
        await().atMost(Duration.ofSeconds(5)).until(closed::get);
    }
}
