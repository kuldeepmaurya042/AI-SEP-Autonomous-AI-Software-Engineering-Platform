package com.aisep.audit;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Audit retention and the operator's archive (DATA-09, FR-AUD-002, FR-AUD-003). The real
 * {@code deployment/audit-archive.sh} runs against the test database with psql: it refuses while the
 * retention is indefinite, exports a checksummed archive, removes exactly the archived records as the
 * schema owner and leaves an anchor, after which the hash chain of the remaining records still verifies.
 * The application role can neither delete audit records nor change anchors.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class AuditArchiveIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("auditarchive");
    private static final Path SCRIPT = Path.of("deployment/audit-archive.sh").toAbsolutePath();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;

    record Run(int exit, String output) {}

    private Run archive(Path etc, Path dest, String... args) throws IOException, InterruptedException {
        List<String> command = new java.util.ArrayList<>(List.of("bash", SCRIPT.toString()));
        command.addAll(List.of(args));
        command.addAll(List.of("--dest", dest.toString()));
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        pb.environment().put("AISEP_ETC", etc.toString());
        pb.environment().remove("PGPASSWORD");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(p.waitFor(), out);
    }

    private Path config() throws IOException {
        Path etc = Files.createTempDirectory("aisep-etc-");
        Files.writeString(etc.resolve("application.yml"), """
                spring:
                  datasource:
                    url: %s   # the test database
                aisep:
                  audit:
                    retention-days: 0
                """.formatted(EmbeddedPostgresSupport.jdbcUrl(DATABASE)));
        Files.writeString(etc.resolve("secrets.env"), "AISEP_DB_OWNER_PASSWORD=" + EmbeddedPostgresSupport.OWNER_PASSWORD + "\n");
        return etc;
    }

    private JsonNode verify(TestHttp admin) {
        return admin.post("/api/v1/admin/audit/verify", Map.of()).json();
    }

    @Test
    @Tag("DATA-09") @Tag("FR-AUD-002") @Tag("FR-AUD-003")
    void oldRecordsAreArchivedByTheOperatorAndTheChainStillVerifies() throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/usr/bin/psql")), "psql is needed to run the archive script");
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        TestHttp admin = new TestHttp(port);
        assertThat(admin.login(adminUser.username(), PASSWORD).status()).isEqualTo(200);
        for (int i = 0; i < 3; i++) {
            admin.post("/api/v1/projects", Map.of("name", "Audit " + i + " " + UUID.randomUUID().toString().substring(0, 4),
                    "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL"));
        }
        JsonNode retention = admin.get("/api/v1/admin/audit/retention").json();
        assertThat(retention.get("retentionDays").asInt()).isZero();
        assertThat(retention.get("pastRetention").asLong()).isZero();
        assertThat(retention.get("archives")).isEmpty();

        // The application role cannot delete audit records or write anchors (FR-AUD-002).
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log WHERE seq = 1").update()).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO audit_chain_anchor (seq, hash, first_seq, records, oldest_at, newest_at, "
                + "archive_name, archive_sha256, archived_at) VALUES (1, decode(repeat('00', 32), 'hex'), 1, 1, now(), now(), 'x', "
                + "repeat('a', 64), now())").update()).isInstanceOf(RuntimeException.class);

        Path etc = config();
        Path dest = Files.createTempDirectory("aisep-audit-archives-");
        Run refused = archive(etc, dest, "--retention", "--yes");
        assertThat(refused.exit()).as(refused.output()).isNotZero();
        assertThat(refused.output()).contains("indefinite");

        long before = jdbc.sql("SELECT count(*) FROM audit_log").query(Long.class).single();
        String tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1).toString();
        Run first = archive(etc, dest, "--before", tomorrow, "--yes");
        assertThat(first.exit()).as(first.output()).isZero();
        Path out = Path.of(first.output().strip().lines().reduce((a, b) -> b).orElseThrow());
        assertThat(out.getFileName().toString()).startsWith("audit-1-");
        Map<String, String> manifest = new java.util.HashMap<>();
        Files.readAllLines(out.resolve("MANIFEST")).forEach(l -> manifest.put(l.substring(0, l.indexOf('=')), l.substring(l.indexOf('=') + 1)));
        long archived = Long.parseLong(manifest.get("records"));
        long last = Long.parseLong(manifest.get("last_seq"));
        assertThat(archived).isGreaterThanOrEqualTo(before);
        assertThat(manifest.get("format")).isEqualTo("ai-sep-audit-archive/1");
        Process check = new ProcessBuilder("sha256sum", "-c", "SHA256SUMS").directory(out.toFile()).redirectErrorStream(true).start();
        assertThat(check.waitFor()).isZero();
        assertThat(Files.readAllLines(out.resolve("audit.csv")).get(0)).startsWith("seq,occurred_at,actor_id");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE seq <= :l").param("l", last).query(Long.class).single()).isZero();

        // The chain of the remaining records verifies from the anchor.
        JsonNode verified = verify(admin);
        assertThat(verified.get("intact").asBoolean()).as(verified.toString()).isTrue();
        assertThat(verified.get("archivedThroughSeq").asLong()).isEqualTo(last);
        admin.post("/api/v1/projects", Map.of("name", "After " + UUID.randomUUID().toString().substring(0, 4),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL"));
        verified = verify(admin);
        assertThat(verified.get("intact").asBoolean()).isTrue();
        assertThat(verified.get("recordsChecked").asLong()).isPositive();

        retention = admin.get("/api/v1/admin/audit/retention").json();
        assertThat(retention.get("archives")).hasSize(1);
        assertThat(retention.get("archives").get(0).get("records").asLong()).isEqualTo(archived);
        assertThat(retention.get("archives").get(0).get("name").asString()).isEqualTo(out.getFileName().toString());
        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_chain_anchor SET records = 1").update()).isInstanceOf(RuntimeException.class);

        // A second archive continues the chain.
        Run second = archive(etc, dest, "--before", tomorrow, "--yes");
        assertThat(second.exit()).as(second.output()).isZero();
        assertThat(second.output()).contains("audit-" + (last + 1) + "-");
        JsonNode again = verify(admin);
        assertThat(again.get("intact").asBoolean()).as(again.toString()).isTrue();
        assertThat(admin.get("/api/v1/admin/audit/retention").json().get("archives")).hasSize(2);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'AUDIT_CHAIN_VERIFIED'").query(Long.class).single())
                .as("verification runs are audited after the archives").isPositive();
    }
}
