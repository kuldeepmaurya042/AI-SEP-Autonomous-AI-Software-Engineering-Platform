package com.aisep.platform.infrastructure.storage;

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
import com.aisep.jobs.api.JobView;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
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
 * A full storage volume (ERR-11): the storage root is a 4 MB tmpfs that the test fills. Uploads get
 * 503 STORAGE_UNAVAILABLE with a clear message and leave nothing behind, a job that writes fails with
 * that cause, readiness reports the storage down, and everything works again once space is freed.
 * Mounting needs root, as in the build workspace; elsewhere the test is skipped.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(StorageFullIT.Writer.class)
class StorageFullIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("storagefull");
    private static final Path MOUNT = mountSmallVolume();

    private static Path mountSmallVolume() {
        try {
            Path dir = Files.createTempDirectory("aisep-smallfs-");
            Process p = new ProcessBuilder("mount", "-t", "tmpfs", "-o", "size=4m", "tmpfs", dir.toString()).redirectErrorStream(true).start();
            return p.waitFor() == 0 ? dir : null;
        } catch (IOException | InterruptedException e) {
            return null;
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        if (MOUNT != null) {
            props.put("aisep.storage.root", MOUNT.resolve("storage").toString());
        }
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("management.endpoint.health.group.readiness.show-components", "always");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void unmount() throws Exception {
        if (MOUNT != null) {
            new ProcessBuilder("umount", MOUNT.toString()).start().waitFor();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Writer {
        @Bean
        JobHandler storageWriter(ArtifactStore store) {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.storage-writer";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    store.store("generated/test/" + UUID.randomUUID() + ".bin", new ByteArrayInputStream(new byte[200_000]), 1_000_000);
                    return JobOutcome.succeeded();
                }
            };
        }
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JobScheduler jobs;
    @Autowired JdbcClient jdbc;

    @Test
    @Tag("ERR-11") @Tag("NFR-REL-05")
    void aFullVolumeGivesAClearErrorAndReadinessDownUntilSpaceIsFreed() throws Exception {
        Assumptions.assumeTrue(MOUNT != null, "mounting a tmpfs needs root");
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        TestHttp http = new TestHttp(port);
        TestHttp anonymous = new TestHttp(port);
        assertThat(http.login(admin.username(), PASSWORD).status()).isEqualTo(200);
        assertThat(http.put("/api/v1/admin/intake/scanner", Map.of("unscannedAcknowledged", true)).status()).isEqualTo(200);
        UUID project = UUID.fromString(http.post("/api/v1/projects", Map.of("name", "Full " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        byte[] doc = "Requirement: orders are confirmed by e-mail. ".repeat(2000).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(http.upload("/api/v1/projects/" + project + "/documents", "ok.txt", doc, Map.of()).status()).isEqualTo(201);
        assertThat(anonymous.get("/actuator/health/readiness").status()).isEqualTo(200);

        Path filler = MOUNT.resolve("filler.bin");
        try (OutputStream out = Files.newOutputStream(filler)) {
            byte[] block = new byte[64 * 1024];
            while (true) {
                out.write(block);
            }
        } catch (IOException full) {
            assertThat(full.getMessage()).contains("No space left");
        }

        TestHttp.Response refused = http.upload("/api/v1/projects/" + project + "/documents", "big.txt", doc, Map.of());
        assertThat(refused.status()).as(refused.body()).isEqualTo(503);
        assertThat(refused.json().get("code").asString()).isEqualTo("STORAGE_UNAVAILABLE");
        assertThat(refused.json().get("detail").asString()).contains("no space left").contains("administrator");
        assertThat(jdbc.sql("SELECT count(*) FROM document_versions v JOIN documents d ON d.id = v.document_id WHERE d.project_id = :p")
                .param("p", project).query(Long.class).single()).isEqualTo(1);
        TestHttp.Response ready = anonymous.get("/actuator/health/readiness");
        assertThat(ready.status()).as(ready.body()).isEqualTo(503);
        assertThat(ready.body()).contains("\"storage\":{\"status\":\"DOWN\"}");
        assertThat(anonymous.get("/actuator/health/liveness").status()).isEqualTo(200);

        UUID job = jobs.submit(JobRequest.of("test.storage-writer", ConcurrencyClass.SYSTEM, "{}").requestedBy(admin.id())).id();
        await().atMost(Duration.ofSeconds(20)).until(() -> jobs.find(job).orElseThrow().status().isTerminal());
        JobView failed = jobs.find(job).orElseThrow();
        assertThat(failed.status()).isEqualTo(JobStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("STORAGE_UNAVAILABLE");
        assertThat(failed.errorMessage()).contains("file storage cannot accept files");

        Files.delete(filler);
        assertThat(anonymous.get("/actuator/health/readiness").status()).isEqualTo(200);
        assertThat(http.upload("/api/v1/projects/" + project + "/documents", "again.txt", doc, Map.of()).status()).isEqualTo(201);
    }
}
