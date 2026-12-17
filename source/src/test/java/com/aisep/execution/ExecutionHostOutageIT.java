package com.aisep.execution;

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
import com.aisep.testsupport.TcpForwarder;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Execution host outage (ERR-09, NFR-REL-05): the connection to the Docker engine is cut through a
 * forwarder. Health turns DEGRADED with HTTP 200 while readiness stays UP, administrators are
 * notified, Test connection fails, and jobs that need the host wait queued until it is back, then run.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(ExecutionHostOutageIT.Probe.class)
class ExecutionHostOutageIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("hostoutage");
    private static final URI DOCKER = URI.create(DockerTestSupport.host());
    private static final TcpForwarder FORWARDER = new TcpForwarder(DOCKER.getHost(), DOCKER.getPort());

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.execution.docker-host", "tcp://" + DOCKER.getHost() + ":" + FORWARDER.port());
        props.put("aisep.execution.monitor-interval", "300ms");
        props.put("aisep.jobs.workers-enabled", "true");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        FORWARDER.close();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probe {
        @Bean
        JobHandler hostProbe() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.host-probe";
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
    @Autowired JdbcClient jdbc;

    private String health(TestHttp http, String path) {
        TestHttp.Response r = http.get(path);
        assertThat(r.status()).as(path + " " + r.body()).isEqualTo(200);
        return r.json().get("status").asString();
    }

    private long notifications(UUID user, String title) {
        return jdbc.sql("SELECT count(*) FROM notifications WHERE user_id = :u AND type = 'SYSTEM_ALERT' AND title = :t")
                .param("u", user).param("t", title).query(Long.class).single();
    }

    @Test
    @Tag("ERR-09") @Tag("NFR-REL-05")
    void anUnreachableExecutionHostDegradesHealthHoldsJobsAndNotifiesAdministrators() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        TestHttp anonymous = new TestHttp(port);
        TestHttp adminHttp = new TestHttp(port);
        assertThat(adminHttp.login(admin.username(), PASSWORD).status()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(20)).until(() -> "UP".equals(health(anonymous, "/actuator/health")));

        FORWARDER.down();
        await().atMost(Duration.ofSeconds(20)).until(() -> "DEGRADED".equals(health(anonymous, "/actuator/health")));
        assertThat(health(anonymous, "/actuator/health/readiness")).as("the UI stays usable").isEqualTo("UP");
        assertThat(health(anonymous, "/actuator/health/liveness")).isEqualTo("UP");
        await().atMost(Duration.ofSeconds(10)).until(() -> notifications(admin.id(), "Execution host unreachable") == 1);
        assertThat(adminHttp.post("/api/v1/admin/integrations/execution-host/test", Map.of()).json().get("lastCheck").get("status")
                .asString()).isEqualTo("FAILED");

        UUID job = jobs.submit(JobRequest.of("test.host-probe", ConcurrencyClass.BUILD, "{}").requestedBy(admin.id())).id();
        UUID unrelated = jobs.submit(JobRequest.of("test.host-probe", ConcurrencyClass.SYSTEM, "{}").requestedBy(admin.id())).id();
        await().atMost(Duration.ofSeconds(10)).until(() -> jobs.find(unrelated).orElseThrow().status() == JobStatus.SUCCEEDED);
        assertThat(jobs.find(job).orElseThrow().status()).as("a build waits for the host").isEqualTo(JobStatus.QUEUED);

        FORWARDER.up();
        await().atMost(Duration.ofSeconds(20)).until(() -> jobs.find(job).orElseThrow().status() == JobStatus.SUCCEEDED);
        assertThat(health(anonymous, "/actuator/health")).isEqualTo("UP");
        await().atMost(Duration.ofSeconds(10)).until(() -> notifications(admin.id(), "Execution host reachable again") == 1);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type IN ('EXECUTION_HOST_UNAVAILABLE','EXECUTION_HOST_AVAILABLE')")
                .query(Long.class).single()).isEqualTo(2);
    }
}
