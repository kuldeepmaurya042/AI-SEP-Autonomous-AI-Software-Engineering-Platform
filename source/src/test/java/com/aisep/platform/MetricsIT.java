package com.aisep.platform;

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
import java.util.Map;
import java.util.UUID;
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

/**
 * Prometheus metrics (NFR-OBS-02, SDD 16): the scrape endpoint is open to an administrator or the
 * configured bearer token only, and exposes the job, access and HTTP metrics. AI and sandbox metrics
 * are checked where those calls happen (AiGatewayIT, ManualRunIT).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(MetricsIT.Probe.class)
class MetricsIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("metrics");
    private static final String TOKEN = "scrape-" + UUID.randomUUID() + "-" + UUID.randomUUID();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.security.metrics-token", TOKEN);
        props.put("aisep.jobs.workers-enabled", "true");
        TestProperties.register(registry, props);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probe {
        @Bean
        JobHandler metricsProbe() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.metrics-probe";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    return context.payloadJson().contains("fail") ? JobOutcome.failed("PROBE_FAILED", "told to fail") : JobOutcome.succeeded();
                }
            };
        }
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JobScheduler jobs;

    @Test
    @Tag("NFR-OBS-02")
    void metricsAreExposedToAdministratorsAndTheScrapeTokenOnly() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        TestHttp ownerHttp = new TestHttp(port);
        assertThat(ownerHttp.login(owner.username(), PASSWORD).status()).isEqualTo(200);
        UUID project = UUID.fromString(ownerHttp.post("/api/v1/projects", Map.of("name", "Metrics " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        TestHttp stranger = new TestHttp(port);
        assertThat(stranger.login(newUser(accounts, Role.USER, false, false).username(), PASSWORD).status()).isEqualTo(200);
        assertThat(stranger.get("/api/v1/projects/" + project).status()).isIn(403, 404);

        UUID ok = jobs.submit(JobRequest.of("test.metrics-probe", ConcurrencyClass.SYSTEM, "{}").requestedBy(owner.id())).id();
        UUID failed = jobs.submit(JobRequest.of("test.metrics-probe", ConcurrencyClass.SYSTEM, "{\"fail\":true}").requestedBy(owner.id())
                .withMaxAttempts(1)).id();
        await().atMost(Duration.ofSeconds(15)).until(() -> jobs.find(ok).orElseThrow().status() == JobStatus.SUCCEEDED
                && jobs.find(failed).orElseThrow().status() == JobStatus.FAILED);

        TestHttp scraper = new TestHttp(port);
        assertThat(scraper.raw("GET", "/actuator/prometheus").status()).isIn(401, 403);
        assertThat(scraper.raw("GET", "/actuator/prometheus", "Authorization", "Bearer wrong-" + TOKEN).status()).isIn(401, 403);
        assertThat(ownerHttp.get("/actuator/prometheus").status()).as("not an administrator").isEqualTo(403);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            TestHttp.Response metrics = scraper.raw("GET", "/actuator/prometheus", "Authorization", "Bearer " + TOKEN);
            assertThat(metrics.status()).isEqualTo(200);
            String body = metrics.body();
            assertThat(body).contains("aisep_jobs_finished_total{class=\"system\",status=\"SUCCEEDED\"}");
            assertThat(body).contains("aisep_jobs_failed_total{class=\"system\",code=\"PROBE_FAILED\",retried=\"false\"}");
            assertThat(body).contains("aisep_jobs_queue_wait_seconds_count{class=\"system\"}");
            assertThat(body).contains("aisep_jobs_running{class=\"build\"}");
            assertThat(body).contains("aisep_jobs_queued{class=\"parse\"}");
            assertThat(body).contains("aisep_access_denied_total{operation=\"PROJECT_READ\"");
            assertThat(body).contains("http_server_requests_seconds_count");
        });

        TestHttp admin = new TestHttp(port);
        assertThat(admin.login(newUser(accounts, Role.ADMIN, false, false).username(), PASSWORD).status()).isEqualTo(200);
        assertThat(admin.get("/actuator/prometheus").status()).isEqualTo(200);
    }
}
