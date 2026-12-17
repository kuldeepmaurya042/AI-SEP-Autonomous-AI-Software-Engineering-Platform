package com.aisep.configuration;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobView;
import com.aisep.platform.api.RateLimits;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;

/**
 * Per-user rate limits on uploads and job submissions (SEC-15): over the limit the request gets 429
 * with Retry-After and leaves nothing behind; repeats with the same idempotency key and work started
 * outside a web request are not counted.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class RateLimitIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("ratelimit");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;
    @Autowired JobScheduler jobs;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private static long version(TestHttp admin) {
        for (JsonNode s : admin.get("/api/v1/admin/settings").json()) {
            if (s.get("key").asString().equals("rate-limits")) {
                return s.get("version").asLong();
            }
        }
        throw new AssertionError("no rate-limits section");
    }

    private long documents(UUID project) {
        return jdbc.sql("SELECT count(*) FROM document_versions v JOIN documents d ON d.id = v.document_id WHERE d.project_id = :p")
                .param("p", project).query(Long.class).single();
    }

    @Test
    @Tag("SEC-15") @Tag("NFR-REL-03")
    void uploadsAndJobSubmissionsAreLimitedPerUser() {
        TestHttp admin = login(newUser(accounts, Role.ADMIN, false, false));
        UserSummary member = newUser(accounts, Role.USER, false, false);
        TestHttp user = login(member);
        TestHttp other = login(newUser(accounts, Role.USER, false, false));
        assertThat(admin.put("/api/v1/admin/intake/scanner", Map.of("unscannedAcknowledged", true)).status()).isEqualTo(200);
        UUID project = UUID.fromString(user.post("/api/v1/projects", Map.of("name", "Rate " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        UUID otherProject = UUID.fromString(other.post("/api/v1/projects", Map.of("name", "Rate2 " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        byte[] text = "Requirement: the shop sells tea.".getBytes(StandardCharsets.UTF_8);

        // Uploads: two per minute.
        long v = version(admin);
        assertThat(admin.put("/api/v1/admin/settings/rate-limits", Map.of("version", v, "values", Map.of("uploadsPerMinute", 2))).status())
                .isEqualTo(200);
        assertThat(user.upload("/api/v1/projects/" + project + "/documents", "a.txt", text, Map.of()).status()).isEqualTo(201);
        assertThat(user.upload("/api/v1/projects/" + project + "/documents", "b.txt", text, Map.of()).status()).isEqualTo(201);
        TestHttp.Response limited = user.upload("/api/v1/projects/" + project + "/documents", "c.txt", text, Map.of());
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.json().get("code").asString()).isEqualTo("RATE_LIMITED");
        assertThat(Long.parseLong(limited.header("Retry-After"))).isBetween(1L, 60L);
        assertThat(documents(project)).isEqualTo(2);
        assertThat(other.upload("/api/v1/projects/" + otherProject + "/documents", "d.txt", text, Map.of()).status())
                .as("limits are per user").isEqualTo(201);

        // Job submissions: each upload starts a parse job. Two per minute for a fresh user.
        assertThat(admin.put("/api/v1/admin/settings/rate-limits", Map.of("version", v + 1,
                "values", Map.of("uploadsPerMinute", 100, "jobSubmissionsPerMinute", 2))).status()).isEqualTo(200);
        UserSummary fresh = newUser(accounts, Role.USER, false, false);
        TestHttp third = login(fresh);
        UUID freshProject = UUID.fromString(third.post("/api/v1/projects", Map.of("name", "Rate3 " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        assertThat(third.upload("/api/v1/projects/" + freshProject + "/documents", "e.txt", text, Map.of()).status()).isEqualTo(201);
        assertThat(third.upload("/api/v1/projects/" + freshProject + "/documents", "f.txt", text, Map.of()).status()).isEqualTo(201);
        TestHttp.Response jobLimited = third.upload("/api/v1/projects/" + freshProject + "/documents", "g.txt", text, Map.of());
        assertThat(jobLimited.status()).isEqualTo(429);
        assertThat(jobLimited.json().get("detail").asString()).contains("job submissions");
        assertThat(documents(freshProject)).as("the refused upload rolled back with its job").isEqualTo(2);
        long jobsOfFresh = jdbc.sql("SELECT count(*) FROM jobs WHERE requested_by = :u").param("u", fresh.id()).query(Long.class).single();
        assertThat(jobsOfFresh).isEqualTo(2);

        // Inside a web request: a repeat with the same idempotency key returns the same job and is not counted.
        UserSummary keyed = newUser(accounts, Role.USER, false, false);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            JobRequest request = JobRequest.of("test.noop", ConcurrencyClass.SYSTEM, "{}").requestedBy(keyed.id())
                    .withIdempotencyKey("same-key-" + UUID.randomUUID());
            JobView first = jobs.submit(request);
            for (int i = 0; i < 5; i++) {
                assertThat(jobs.submit(request).id()).isEqualTo(first.id());
            }
            jobs.submit(JobRequest.of("test.noop", ConcurrencyClass.SYSTEM, "{}").requestedBy(keyed.id()));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> jobs.submit(
                    JobRequest.of("test.noop", ConcurrencyClass.SYSTEM, "{}").requestedBy(keyed.id())))
                    .isInstanceOf(RateLimits.Exceeded.class);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
        // Outside a web request (jobs, schedules, agents) the per-user limit does not apply.
        for (int i = 0; i < 5; i++) {
            jobs.submit(JobRequest.of("test.noop", ConcurrencyClass.SYSTEM, "{}").requestedBy(keyed.id()));
        }
    }
}
