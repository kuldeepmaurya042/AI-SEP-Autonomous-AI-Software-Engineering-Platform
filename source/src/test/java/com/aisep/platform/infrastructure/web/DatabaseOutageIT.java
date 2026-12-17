package com.aisep.platform.infrastructure.web;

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
import java.time.Instant;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Database outage (ERR-10, NFR-REL-05): the connection to PostgreSQL is cut through a forwarder.
 * Requests get 503 with Retry-After (also when the session itself cannot be loaded), readiness fails
 * while liveness stays up, and after reconnection requests and queued jobs continue without a restart.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(DatabaseOutageIT.Probe.class)
class DatabaseOutageIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("dboutage");
    private static final URI DB = URI.create(EmbeddedPostgresSupport.jdbcUrl(DATABASE).substring("jdbc:".length()));
    private static final TcpForwarder FORWARDER = new TcpForwarder("127.0.0.1", DB.getPort());

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        String url = "jdbc:postgresql://127.0.0.1:" + FORWARDER.port() + DB.getPath();
        props.put("spring.datasource.url", url);
        props.put("spring.flyway.url", url);
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("management.endpoint.health.group.readiness.show-components", "always");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        FORWARDER.close();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probe {
        @Bean
        JobHandler dbProbe() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.db-probe";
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
    @Tag("ERR-10") @Tag("NFR-REL-05")
    void requestsGet503DuringADatabaseOutageAndEverythingContinuesAfterwards() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp http = new TestHttp(port);
        TestHttp anonymous = new TestHttp(port);
        assertThat(http.login(user.username(), PASSWORD).status()).isEqualTo(200);
        assertThat(http.get("/api/v1/projects").status()).isEqualTo(200);
        UUID job = jobs.submit(JobRequest.of("test.db-probe", ConcurrencyClass.SYSTEM, "{}").requestedBy(user.id())
                .runAfter(Instant.now().plusSeconds(4))).id();

        FORWARDER.down();
        TestHttp.Response during = http.get("/api/v1/projects");
        assertThat(during.status()).as(during.body()).isEqualTo(503);
        assertThat(during.header("Retry-After")).isEqualTo("30");
        assertThat(during.json().get("code").asString()).isEqualTo("DATABASE_UNAVAILABLE");
        assertThat(during.body()).doesNotContain("jdbc").doesNotContain("postgres");
        TestHttp.Response readiness = anonymous.get("/actuator/health/readiness");
        assertThat(readiness.status()).as(readiness.body()).isEqualTo(503);
        assertThat(anonymous.get("/actuator/health/liveness").status()).isEqualTo(200);
        TestHttp.Response login = new TestHttp(port).login(user.username(), PASSWORD);
        assertThat(login.status()).as(login.body()).isEqualTo(503);
        // Hold the outage past the job's start time, so the worker meets it too.
        await().pollDelay(Duration.ofSeconds(5)).atMost(Duration.ofSeconds(6)).until(() -> true);

        FORWARDER.up();
        await().atMost(Duration.ofSeconds(30)).until(() -> http.get("/api/v1/projects").status() == 200);
        assertThat(anonymous.get("/actuator/health/readiness").status()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30)).until(() -> jobs.find(job).orElseThrow().status() == JobStatus.SUCCEEDED);
    }
}
