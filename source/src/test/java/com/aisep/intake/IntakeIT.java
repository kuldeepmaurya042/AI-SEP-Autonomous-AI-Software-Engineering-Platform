package com.aisep.intake;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.execution.DockerTestSupport;
import com.aisep.execution.application.ImageRegistry;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.intake.api.DocumentFragments;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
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
 * The document intake pipeline end to end (FR-DOC-001..013): upload through the API, signature check,
 * malware scan (protocol stand-in), immutable versions, parsing and OCR in the real {@code parse}
 * sandbox over the mutually authenticated container engine, and project-scoped reading.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class IntakeIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("intake");
    private static final FakeClamd CLAMD;

    static {
        try {
            CLAMD = new FakeClamd();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("aisep.intake.clamav-host", "127.0.0.1");
        props.put("aisep.intake.clamav-port", Integer.toString(CLAMD.port()));
        props.put("aisep.limits.upload-file-mb", "1");
        props.put("aisep.limits.upload-project-mb", "2");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() throws IOException {
        CLAMD.close();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired ImageRegistry images;
    @Autowired JobScheduler jobs;
    @Autowired JdbcClient jdbc;
    @Autowired DocumentFragments documentFragments;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private static byte[] fixture(String name) {
        try (InputStream in = IntakeIT.class.getResourceAsStream("/intake/" + name)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private UUID project(TestHttp owner) {
        JsonNode p = owner.post("/api/v1/projects", Map.of("name", "Intake " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json();
        return UUID.fromString(p.get("id").asString());
    }

    private void registerParseImage(UUID admin) {
        if (images.list().stream().noneMatch(i -> i.name().equals("parse"))) {
            images.register(admin, "parse", "aisep/parse:1", "TOOL", "Apache Tika 3.3.3 and Tesseract");
        }
    }

    private JsonNode uploadAndParse(TestHttp http, UUID project, String name) {
        TestHttp.Response r = http.upload("/api/v1/projects/" + project + "/documents", name, fixture(name), Map.of());
        assertThat(r.status()).as(name + ": " + r.body()).isEqualTo(201);
        UUID job = UUID.fromString(r.json().get("jobId").asString());
        await().atMost(Duration.ofSeconds(180)).until(() -> jobs.find(job).orElseThrow().status().isTerminal());
        String doc = r.json().get("documentId").asString();
        return http.get("/api/v1/documents/" + doc + "/versions").json().get(0);
    }

    private List<JsonNode> fragments(TestHttp http, JsonNode version) {
        List<JsonNode> list = new ArrayList<>();
        http.get("/api/v1/documents/" + version.get("documentId").asString() + "/versions/" + version.get("versionNo").asInt()
                + "/fragments").json().forEach(list::add);
        return list;
    }

    private static String all(List<JsonNode> fragments) {
        StringBuilder sb = new StringBuilder();
        fragments.forEach(f -> sb.append(f.get("content").asString()).append('\n'));
        return sb.toString();
    }

    @Test
    @Tag("FR-DOC-002") @Tag("FR-DOC-006") @Tag("FR-DOC-007") @Tag("FR-DOC-008") @Tag("FR-DOC-009") @Tag("FR-DOC-010")
    void parsesEachSupportedFormatInTheSandboxWithSourceReferences() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        registerParseImage(admin.id());
        TestHttp o = login(owner);
        UUID project = project(o);

        JsonNode pdf = uploadAndParse(o, project, "requirements.pdf");
        assertThat(pdf.get("parseStatus").asString()).as(pdf.toString()).isEqualTo("OK");
        assertThat(pdf.get("scanStatus").asString()).isEqualTo("CLEAN");
        assertThat(pdf.get("detectedType").asString()).isEqualTo("application/pdf");
        List<JsonNode> pdfFragments = fragments(o, pdf);
        assertThat(all(pdfFragments)).contains("REQ-1", "REQ-3");
        JsonNode ocr = pdfFragments.stream().filter(f -> f.get("kind").asString().equals("OCR")).findFirst().orElseThrow();
        assertThat(ocr.get("ref").get("page").asInt()).isEqualTo(3);
        assertThat(ocr.get("content").asString()).contains("REQ-9");
        assertThat(ocr.get("confidence").asDouble()).isGreaterThan(60);
        assertThat(pdfFragments.stream().filter(f -> f.get("content").asString().contains("REQ-3")).findFirst().orElseThrow()
                .get("ref").get("page").asInt()).isEqualTo(2);

        JsonNode docx = uploadAndParse(o, project, "payments.docx");
        assertThat(docx.get("parseStatus").asString()).isEqualTo("OK");
        List<JsonNode> docxFragments = fragments(o, docx);
        assertThat(docxFragments).anyMatch(f -> f.get("kind").asString().equals("TABLE") && f.get("content").asString().contains("Must"));
        assertThat(all(docxFragments)).contains("REQ-10 Payments are authorised");

        JsonNode xlsx = uploadAndParse(o, project, "backlog.xlsx");
        List<JsonNode> sheets = fragments(o, xlsx);
        assertThat(sheets).anyMatch(f -> "NonFunctional".equals(f.get("ref").path("sheet").asString())
                && f.get("content").asString().contains("NFR-1"));

        JsonNode pptx = uploadAndParse(o, project, "vision.pptx");
        assertThat(fragments(o, pptx)).anyMatch(f -> f.get("ref").path("slide").asInt() == 2
                && f.get("content").asString().contains("Scope"));

        JsonNode png = uploadAndParse(o, project, "scan.png");
        assertThat(fragments(o, png)).anyMatch(f -> f.get("kind").asString().equals("OCR")
                && f.get("content").asString().contains("archive invoices"));

        JsonNode encrypted = uploadAndParse(o, project, "encrypted.pdf");
        assertThat(encrypted.get("parseStatus").asString()).isEqualTo("ENCRYPTED");
        assertThat(encrypted.get("parseDetail").asString()).isNotBlank();
        JsonNode corrupt = uploadAndParse(o, project, "corrupt.pdf");
        assertThat(corrupt.get("parseStatus").asString()).isEqualTo("CORRUPT");

        String text = o.get("/api/v1/documents/" + pdf.get("documentId").asString() + "/versions/1/text").body();
        assertThat(text).contains("--- ocr {\"page\": 3} confidence=").contains("REQ-2");

        assertThat(documentFragments.currentFragments(project)).anyMatch(f -> f.documentName().equals("payments.docx")
                && f.content().contains("REQ-10"));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'DOCUMENT_PARSED' AND project_id = :p")
                .param("p", project).query(Long.class).single()).isEqualTo(7);
    }

    @Test
    @Tag("FR-DOC-011") @Tag("FR-DOC-012") @Tag("FR-DOC-013") @Tag("FR-DOC-001") @Tag("SEC-02")
    void versionsAreImmutableHashedAndReadableOnlyByMembers() throws Exception {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        UserSummary outsider = newUser(accounts, Role.USER, false, false);
        registerParseImage(admin.id());
        TestHttp o = login(owner);
        UUID project = project(o);
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));

        byte[] v1 = "# Scope\n\nREQ-1 first\n".getBytes(StandardCharsets.UTF_8);
        byte[] v2 = "# Scope\n\nREQ-1 second\n".getBytes(StandardCharsets.UTF_8);
        TestHttp.Response first = o.upload("/api/v1/projects/" + project + "/documents", "scope.md", v1, Map.of());
        assertThat(first.status()).as(first.body()).isEqualTo(201);
        String doc = first.json().get("documentId").asString();
        TestHttp.Response second = o.upload("/api/v1/projects/" + project + "/documents", "Scope.MD", v2, Map.of());
        assertThat(second.json().get("documentId").asString()).as("same logical name, any case").isEqualTo(doc);
        assertThat(second.json().get("versionNo").asInt()).isEqualTo(2);
        TestHttp.Response third = o.upload("/api/v1/projects/" + project + "/documents", "renamed.md", v1,
                Map.of("documentId", doc));
        assertThat(third.json().get("versionNo").asInt()).isEqualTo(3);

        TestHttp vw = login(viewer);
        JsonNode versions = vw.get("/api/v1/documents/" + doc + "/versions").json();
        assertThat(versions.size()).isEqualTo(3);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(v1));
        assertThat(versions.get(0).get("sha256").asString()).isEqualTo(sha);
        assertThat(vw.download("/api/v1/documents/" + doc + "/versions/1/original")).isEqualTo(v1);
        assertThat(vw.download("/api/v1/documents/" + doc + "/versions/2/original")).isEqualTo(v2);
        TestHttp.Response raw = vw.get("/api/v1/documents/" + doc + "/versions/1/original");
        assertThat(raw.header("Content-Disposition")).startsWith("attachment");
        assertThat(raw.header("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(vw.get("/api/v1/documents/" + doc).json().get("currentVersion").asInt()).isEqualTo(3);
        assertThat(vw.upload("/api/v1/projects/" + project + "/documents", "x.md", v1, Map.of()).status())
                .as("viewers cannot upload").isEqualTo(403);

        TestHttp out = login(outsider);
        assertThat(out.get("/api/v1/documents/" + doc).status()).as("non-members do not learn it exists").isEqualTo(404);
        assertThat(out.get("/api/v1/documents/" + doc + "/versions/1/original").status()).isEqualTo(404);
        assertThat(out.get("/api/v1/projects/" + project + "/documents").status()).isEqualTo(404);
        UUID otherProject = project(out);
        assertThat(out.upload("/api/v1/projects/" + otherProject + "/documents", "steal.md", v1, Map.of("documentId", doc)).status())
                .as("a document of another project cannot be versioned").isEqualTo(404);
        assertThat(out.get("/api/v1/documents/" + UUID.randomUUID()).status()).isEqualTo(404);

        TestHttp.Response typed = o.post("/api/v1/projects/" + project + "/documents/text",
                Map.of("title", "Typed requirements", "markdown", "REQ-40 Typed in the editor."));
        assertThat(typed.status()).as(typed.body()).isEqualTo(201);
        assertThat(typed.json().get("scanStatus").asString()).isEqualTo("NOT_APPLICABLE");
        assertThat(typed.json().get("parseStatus").asString()).isEqualTo("OK");
        assertThat(typed.json().get("originalFilename").asString()).isEqualTo("Typed requirements.md");
        assertThat(documentFragments.currentFragments(project)).anyMatch(f -> f.content().contains("REQ-40"));

    }

    @Test
    @Tag("FR-DOC-003") @Tag("FR-DOC-004") @Tag("FR-DOC-005")
    void refusesInfectedMismatchedAndOversizedFiles() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        UUID project = project(o);
        String base = "/api/v1/projects/" + project + "/documents";

        TestHttp.Response infected = o.upload(base, "readme.txt", FakeClamd.EICAR.getBytes(StandardCharsets.US_ASCII), Map.of());
        assertThat(infected.status()).isEqualTo(422);
        assertThat(infected.json().get("code").asString()).isEqualTo("FILE_INFECTED");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'DOCUMENT_INFECTED' AND project_id = :p")
                .param("p", project).query(Long.class).single()).isEqualTo(1);
        assertThat(o.get(base).json().size()).as("nothing stored as a document").isZero();
        // FR-DOC-005 (OPEN-M6-01): the uploader and every administrator are notified in-app (M17).
        for (UserSummary u : java.util.List.of(owner, admin)) {
            tools.jackson.databind.JsonNode n = login(u).get("/api/v1/notifications").json().get("items");
            assertThat(n.toString()).as(u.username()).contains("Infected upload quarantined").contains("readme.txt")
                    .contains("SECURITY_ALERT");
        }

        TestHttp.Response renamed = o.upload(base, "report.docx", fixture("requirements.pdf"), Map.of());
        assertThat(renamed.status()).isEqualTo(422);
        assertThat(renamed.json().get("code").asString()).isEqualTo("TYPE_MISMATCH");

        TestHttp.Response exe = o.upload(base, "tool.exe", new byte[] {'M', 'Z'}, Map.of());
        assertThat(exe.json().get("code").asString()).isEqualTo("TYPE_NOT_ACCEPTED");

        byte[] big = new byte[1024 * 1024 + 10];
        java.util.Arrays.fill(big, (byte) 'a');
        TestHttp.Response tooBig = o.upload(base, "big.txt", big, Map.of());
        assertThat(tooBig.status()).isEqualTo(413);
        assertThat(tooBig.json().get("code").asString()).isEqualTo("FILE_TOO_LARGE");

        byte[] nearly = new byte[900 * 1024];
        java.util.Arrays.fill(nearly, (byte) 'b');
        assertThat(o.upload(base, "a.txt", nearly, Map.of()).status()).isEqualTo(201);
        assertThat(o.upload(base, "b.txt", nearly, Map.of()).status()).isEqualTo(201);
        TestHttp.Response quota = o.upload(base, "c.txt", nearly, Map.of());
        assertThat(quota.status()).isEqualTo(413);
        assertThat(quota.json().get("code").asString()).isEqualTo("PROJECT_QUOTA");
    }
}
