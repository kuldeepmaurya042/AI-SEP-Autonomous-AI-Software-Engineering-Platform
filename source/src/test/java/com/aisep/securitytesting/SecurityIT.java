package com.aisep.securitytesting;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.execution.DockerTestSupport;
import com.aisep.execution.application.ImageRegistry;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.orchestration.OrchestrationFixture;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.scm.ZipFixtures;
import com.aisep.scm.api.SourceStatus;
import com.aisep.securitytesting.application.FindingService;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Security testing in the real Docker sandbox (FR-SCN-001..008, BR-31): no scan without a confirmed
 * scope, targets limited to the project's own sandbox targets, ZAP against the project's test
 * environment, Trivy configuration, secret and image scans, a Trivy vulnerability scan reported as
 * not run because the image has no database, Dependency-Check with the labelled test-fixture data
 * image, SonarQube read from a simulated server, findings only from the tools' reports, AI review
 * findings kept apart until confirmed, verification by re-running the originating check, and the
 * Security Assessment Report.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class SecurityIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("security");
    private static final WireMockServer SONAR = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));

    static {
        SONAR.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("aisep.security.active-scan-minutes", "1");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        SONAR.stop();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired AiCatalogService catalog;
    @Autowired AgentDefinitionService definitions;
    @Autowired OptInService optIns;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired ProjectDirectory projects;
    @Autowired ClarificationService clarification;
    @Autowired Capabilities capabilities;
    @Autowired ImageRegistry images;
    @Autowired List<ToolProvider> providers;
    @Autowired FindingService findingService;
    @Autowired SourceStatus source;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;

    private ToolProvider.Result call(UUID project, UUID user, String role, String tool, Map<String, ?> input) {
        ToolProvider p = providers.stream().filter(x -> x.tools().stream().anyMatch(t -> t.key().equals(tool))).findFirst()
                .orElseThrow();
        return p.execute(new ToolProvider.Invocation(UUID.randomUUID(), UUID.randomUUID(), project, user, role, tool,
                json.writeValueAsString(input)));
    }

    private JsonNode scan(TestHttp h, String base, String tool, String target) {
        Map<String, String> body = target == null ? Map.of("tool", tool) : Map.of("tool", tool, "target", target);
        TestHttp.Response r = h.send("POST", base + "/security/scans", body, "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(r.status()).as(r.body()).isIn(200, 202);
        String id = r.json().get("scanId").asString();
        await().atMost(Duration.ofSeconds(420)).pollInterval(Duration.ofSeconds(2)).until(() -> {
            for (JsonNode s : h.get(base + "/security/scans").json()) {
                if (s.get("id").asString().equals(id)) {
                    return !"RUNNING".equals(s.get("status").asString());
                }
            }
            return false;
        });
        for (JsonNode s : h.get(base + "/security/scans").json()) {
            if (s.get("id").asString().equals(id)) {
                System.out.println("SCAN " + tool + ": " + s.get("status") + " " + s.get("summary"));
                return s;
            }
        }
        throw new AssertionError("scan vanished");
    }

    private JsonNode finding(TestHttp h, String base, String rule) {
        for (JsonNode f : h.get(base + "/security/findings").json()) {
            if (f.get("ruleId").asString().equals(rule)) {
                return f;
            }
        }
        throw new AssertionError("no finding for " + rule + ": " + h.get(base + "/security/findings").body());
    }

    @Test
    @Tag("FR-SCN-001") @Tag("FR-SCN-002") @Tag("FR-SCN-003") @Tag("FR-SCN-004") @Tag("FR-SCN-005") @Tag("FR-SCN-006")
    @Tag("FR-SCN-007") @Tag("FR-SCN-008") @Tag("BR-31")
    void securityTestingInTheSandbox() throws Exception {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        for (String[] i : List.of(new String[] {"shell", "aisep/base:noble", "BUILD"},
                new String[] {"python", "aisep/python:1", "RUNTIME"}, new String[] {"node", "aisep/node:1", "RUNTIME"}, new String[] {"zap", "aisep/zap:1", "TOOL"},
                new String[] {"trivy", "aisep/trivy:1", "TOOL"}, new String[] {"depcheck", "aisep/depcheck:test-fixture", "TOOL"})) {
            if (images.list().stream().noneMatch(x -> x.name().equals(i[0]))) {
                images.register(admin.id(), i[0], i[1], i[2], i[0]);
            }
        }
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary st = newUser(accounts, Role.USER, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), st.id(), Capability.SECURITY_TESTER, null);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        capabilities.grant(admin.id(), owner.id(), Capability.TESTER, null);
        OrchestrationFixture fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        TestHttp o = fx.login(owner);
        Path commonsIo = Path.of(org.apache.commons.io.IOUtils.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String token = "ghp_" + "aBcDeFgHiJkLmNoPqRsTuVwXyZ0123456789";
        byte[] zip = new ZipFixtures().file("README.md", "# Coffee shop\n").file("build.sh", "echo built\n")
                .file("Dockerfile", "FROM ubuntu:latest\nUSER root\nRUN apt-get update\n")
                .file("config.ini", "github_token = " + token + "\n")
                .file("lib/" + commonsIo.getFileName(), Files.readAllBytes(commonsIo), 0100644)
                .file("site/index.html", "<!doctype html><title>Coffee shop</title><h1>Welcome</h1><a href=\"/menu.html\">Menu</a>")
                .file("site/menu.html", "<!doctype html><title>Menu</title><p>Espresso</p>").bytes();
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("DEVELOPMENT", "TESTING"), 3,
                zip, List.<String[]>of(new String[] {"FUNCTIONAL", "Customers can sign in."}), List.of("echo tests"));
        lifecycle.transition(project, ProjectState.BASELINED, ProjectState.IN_PROGRESS, null, "t");
        for (UserSummary u : List.of(st, dev)) {
            o.post("/api/v1/projects/" + project + "/members", Map.of("userId", u.id().toString(), "role", "CONTRIBUTOR"));
        }
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));
        TestHttp s = fx.login(st);
        TestHttp d = fx.login(dev);
        TestHttp v = fx.login(viewer);
        String base = "/api/v1/projects/" + project;
        // The test environment the ZAP scan targets (the project's own sandbox environment).
        TestHttp.Response env = o.send("PUT", base + "/test-assets/content?path=env/web.yaml", Map.of("content", """
                baseUrl: http://web:8080
                services:
                  - name: web
                    profile: static-web
                    root: site
                    port: 8080
                """, "expectedVersion", 0));
        assertThat(env.status()).as(env.body()).isEqualTo(200);

        // No scan without a confirmed scope (FR-SCN-001).
        TestHttp.Response refused = s.send("POST", base + "/security/scans", Map.of("tool", "TRIVY_SECRET"));
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.json().get("code").asString()).isEqualTo("NO_SCOPE");

        Instant now = Instant.now();
        Map<String, Object> scope = Map.of(
                "targets", List.of(Map.of("type", "TEST_ENVIRONMENT", "ref", "env/web.yaml", "authHeaderName", "Authorization",
                        "authHeaderValue", "Bearer scan-test-credential-123"), Map.of("type", "SOURCE", "ref", ""),
                        Map.of("type", "IMAGE", "ref", "python")),
                "tools", List.of("ZAP_BASELINE", "ZAP_ACTIVE", "TRIVY_FS", "TRIVY_CONFIG", "TRIVY_SECRET", "TRIVY_IMAGE",
                        "DEPENDENCY_CHECK"),
                "windowStart", now.minus(1, ChronoUnit.HOURS).toString(), "windowEnd", now.plus(1, ChronoUnit.DAYS).toString(),
                "authorizationStatement", "The project Owner authorizes scans of the project's own sandbox test environment.");
        // Only the project's own sandbox targets (D-167); viewers and Owners without the capability cannot propose.
        Map<String, Object> external = new java.util.HashMap<>(scope);
        external.put("targets", List.of(Map.of("type", "EXTERNAL_URL", "ref", "https://example.com")));
        assertThat(s.post(base + "/security/scopes", external).status()).isEqualTo(400);
        assertThat(v.post(base + "/security/scopes", scope).status()).isEqualTo(403);
        assertThat(o.post(base + "/security/scopes", scope).status()).isEqualTo(403);
        // The agent proposes; only a person confirms.
        ToolProvider.Result proposed = call(project, st.id(), "SECURITY_TESTER", "propose_security_scope", Map.of(
                "targets", List.of(Map.of("type", "SOURCE")), "tools", List.of("TRIVY_SECRET"),
                "windowStart", now.toString(), "windowEnd", now.plus(1, ChronoUnit.DAYS).toString(),
                "authorizationStatement", "Proposed by the agent for the Security Tester to confirm."));
        assertThat(proposed.content()).contains("must confirm");
        assertThat(s.send("POST", base + "/security/scans", Map.of("tool", "TRIVY_SECRET")).json().get("code").asString())
                .as("a draft admits no scan").isEqualTo("NO_SCOPE");
        TestHttp.Response draftResponse = s.post(base + "/security/scopes", scope);
        assertThat(draftResponse.status()).as(draftResponse.body()).isEqualTo(201);
        JsonNode draft = draftResponse.json();
        assertThat(draft.get("status").asString()).isEqualTo("DRAFT");
        assertThat(draft.toString()).doesNotContain("scan-test-credential").contains("\"authenticated\":true");
        assertThat(v.post("/api/v1/security/scopes/" + draft.get("id").asString() + "/confirm", Map.of()).status()).isEqualTo(403);
        JsonNode confirmed = s.post("/api/v1/security/scopes/" + draft.get("id").asString() + "/confirm", Map.of()).json();
        assertThat(confirmed.get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(confirmed.get("active").asBoolean()).isTrue();
        assertThat(s.send("POST", base + "/security/scans", Map.of("tool", "SONARQUBE")).json().get("code").asString())
                .isEqualTo("TOOL_NOT_IN_SCOPE");
        assertThat(s.send("POST", base + "/security/scans", Map.of("tool", "TRIVY_IMAGE", "target", "zap")).json().get("code")
                .asString()).isEqualTo("TARGET_NOT_IN_SCOPE");
        assertThat(d.send("POST", base + "/security/scans", Map.of("tool", "TRIVY_SECRET")).status()).isEqualTo(403);

        // Trivy secret and configuration scans of the source; the secret's value is never copied.
        JsonNode secretScan = scan(s, base, "TRIVY_SECRET", null);
        assertThat(secretScan.get("status").asString()).isEqualTo("INGESTED");
        JsonNode secret = finding(s, base, "github-pat");
        assertThat(secret.get("severity").asString()).isEqualTo("CRITICAL");
        assertThat(secret.get("confirmation").asString()).isEqualTo("TOOL");
        assertThat(secret.get("cwe").asInt()).isEqualTo(798);
        assertThat(s.get(base + "/security/findings").body()).doesNotContain(token);
        JsonNode configScan = scan(s, base, "TRIVY_CONFIG", null);
        assertThat(configScan.get("summary").get("findings").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(finding(s, base, "DS-0002").get("severity").asString()).isEqualTo("HIGH");

        // A vulnerability scan without a database is reported as not run, with the reason.
        JsonNode fsScan = scan(s, base, "TRIVY_FS", null);
        assertThat(fsScan.get("status").asString()).isEqualTo("NOT_RUN");
        assertThat(fsScan.get("summary").get("reason").asString()).contains("no Trivy vulnerability database");

        // Dependency-Check with the labelled test-fixture data (CVE-2099-0001 is not a real vulnerability).
        JsonNode dcScan = scan(s, base, "DEPENDENCY_CHECK", null);
        assertThat(dcScan.get("status").asString()).as(dcScan.toString()).isEqualTo("INGESTED");
        JsonNode cve = finding(s, base, "CVE-2099-0001");
        assertThat(cve.get("severity").asString()).isEqualTo("CRITICAL");
        assertThat(cve.get("location").get("file").asString()).contains("commons-io");

        // An image scan of a registered runtime image (secrets; vulnerabilities need a database).
        JsonNode imageScan = scan(s, base, "TRIVY_IMAGE", "python");
        assertThat(imageScan.get("status").asString()).isEqualTo("INGESTED");
        assertThat(imageScan.get("summary").get("notes").toString()).contains("vulnerabilities not scanned");

        // ZAP against the project's test environment, with the authentication header from the scope.
        JsonNode zapScan = scan(s, base, "ZAP_BASELINE", null);
        assertThat(zapScan.get("status").asString()).as(zapScan.toString()).isEqualTo("INGESTED");
        assertThat(zapScan.get("summary").get("findings").asInt()).isPositive();
        JsonNode zapFindings = s.get(base + "/security/findings?tool=ZAP_BASELINE").json();
        assertThat(zapFindings.findValuesAsString("ruleId")).anyMatch(r -> r.startsWith("zap:"));
        assertThat(zapFindings.get(0).get("location").get("site").asString()).isEqualTo("http://web:8080");
        String commands = jdbc.sql("SELECT commands::text FROM sandbox_runs WHERE id = :r")
                .param("r", UUID.fromString(zapScan.get("sandboxRunId").asString())).query(String.class).single();
        assertThat(commands).contains("zap-auto").contains("ZAP_AUTH_HEADER").doesNotContain("scan-test-credential");
        // ZAP's active checks against the same environment, authenticated with the scope's header.
        JsonNode activeScan = scan(s, base, "ZAP_ACTIVE", null);
        assertThat(activeScan.get("status").asString()).as(activeScan.toString()).isEqualTo("INGESTED");
        assertThat(jdbc.sql("SELECT commands::text FROM sandbox_runs WHERE id = :r")
                .param("r", UUID.fromString(activeScan.get("sandboxRunId").asString())).query(String.class).single())
                .contains("activeScan").doesNotContain("scan-test-credential");
        assertThat(jdbc.sql("SELECT count(*) FROM sandbox_runs WHERE kind = 'SCAN' AND network = 'NONE'").query(Long.class).single())
                .as("scans have no network beyond their environment").isGreaterThanOrEqualTo(6);

        // Lifecycle: the Developer fixes the secret; the platform moves it to RETEST on a build containing the fix;
        // re-running the originating check verifies and closes it (FR-SCN-006, FR-SCN-007).
        String sid = secret.get("id").asString();
        String tr = "/api/v1/security/findings/" + sid + "/transitions";
        assertThat(s.post(tr, Map.of("to", "ASSIGNED", "assigneeId", dev.id().toString())).json().get("status").asString())
                .isEqualTo("ASSIGNED");
        assertThat(d.post(tr, Map.of("to", "IN_PROGRESS")).json().get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(call(project, dev.id(), "DEVELOPER", "write_file", Map.of("path", "config.ini", "content",
                "github_token = ${GITHUB_TOKEN}\n")).error()).isFalse();
        ToolProvider.Result commit = call(project, dev.id(), "DEVELOPER", "commit_changes", Map.of("message", "Remove the token",
                "branch", "aisep/sf-secret"));
        Matcher m = Pattern.compile("Committed ([0-9a-f]{40})").matcher(commit.content());
        assertThat(m.find()).as(commit.content()).isTrue();
        String fix = m.group(1);
        assertThat(d.post(tr, Map.of("to", "FIXED", "fixCommit", fix)).json().get("status").asString()).isEqualTo("FIXED");
        assertThat(d.post(tr, Map.of("to", "CLOSED")).status()).as("the developer cannot close").isIn(403, 422);
        TestHttp.Response build = d.send("POST", base + "/builds", Map.of(), "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(build.status()).as(build.body()).isEqualTo(202);
        await().atMost(Duration.ofSeconds(180)).pollInterval(Duration.ofSeconds(1)).until(() ->
                "RETEST".equals(s.get("/api/v1/security/findings/" + sid).json().get("finding").get("status").asString()));
        JsonNode rescan = scan(s, base, "TRIVY_SECRET", null);
        assertThat(rescan.get("summary").get("closed").toString()).contains(secret.get("key").asString());
        JsonNode closed = s.get("/api/v1/security/findings/" + sid).json();
        assertThat(closed.get("finding").get("status").asString()).isEqualTo("CLOSED");
        JsonNode last = closed.get("history").get(closed.get("history").size() - 1);
        assertThat(last.get("comment").asString()).contains("re-run of the originating check");
        assertThat(closed.get("history").findValuesAsString("actorKind")).contains("SYSTEM");

        // AI review findings stay apart until confirmed with evidence (FR-SCN-005).
        ToolProvider.Result review = call(project, st.id(), "SECURITY_TESTER", "submit_review_finding", Map.of("category", "IDOR",
                "title", "Orders readable by id without an ownership check", "description", "GET /orders/{id} returns any order.",
                "severity", "HIGH", "cwe", 639, "file", "src/orders.py", "line", 12));
        assertThat(review.content()).contains("AI-REVIEW");
        call(project, st.id(), "SECURITY_TESTER", "submit_review_finding", Map.of("category", "SSRF", "title",
                "Image fetch follows arbitrary URLs", "description", "The avatar import fetches any URL.", "severity", "MEDIUM"));
        JsonNode idor = finding(s, base, "review:IDOR");
        assertThat(idor.get("confirmation").asString()).isEqualTo("AI_REVIEW");
        assertThat(s.post("/api/v1/security/findings/" + idor.get("id").asString() + "/transitions", Map.of("to", "ASSIGNED",
                "assigneeId", dev.id().toString())).json().get("code").asString()).isEqualTo("NEEDS_CONFIRMATION");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "submit_review_finding", Map.of("confirm", idor.get("key").asString()))
                .content()).contains("Confirm with");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "submit_review_finding", Map.of("confirm", idor.get("key").asString(),
                "toolFinding", finding(s, base, "DS-0002").get("key").asString())).content()).contains("is confirmed");

        // Defects for confirmed findings, linked both ways (FR-SCN-006).
        String defectKey = s.post("/api/v1/security/findings/" + cve.get("id").asString() + "/defect", Map.of()).json()
                .get("defectKey").asString();
        JsonNode defects = s.get(base + "/defects").json();
        JsonNode defect = defects.get(0);
        assertThat(defect.get("defectKey").asString()).isEqualTo(defectKey);
        assertThat(defect.get("source").asString()).isEqualTo("SECURITY_FINDING");
        assertThat(s.get("/api/v1/defects/" + defect.get("id").asString()).json().get("links").findValuesAsString("target"))
                .contains(cve.get("key").asString());
        assertThat(s.post("/api/v1/security/findings/" + cve.get("id").asString() + "/defect", Map.of()).status()).isEqualTo(409);
        assertThat(s.post("/api/v1/defects/" + defect.get("id").asString() + "/links", Map.of("type", "FINDING", "target",
                "SF-9999")).status()).isEqualTo(400);

        // Deferral needs the Owner.
        String ds = finding(s, base, "DS-0026").get("id").asString();
        assertThat(s.post("/api/v1/security/findings/" + ds + "/transitions", Map.of("to", "DEFERRED", "comment",
                "Base image change is planned for the next release")).json().get("pendingOwner").asBoolean()).isTrue();
        assertThat(o.post("/api/v1/security/findings/" + ds + "/owner-request/decision", Map.of("approve", true)).json()
                .get("status").asString()).isEqualTo("DEFERRED");

        // SonarQube from the administrator's server (simulated with its documented Web API responses).
        SONAR.stubFor(get(urlPathEqualTo("/api/issues/search")).withHeader("Authorization", equalTo("Bearer squ_test_token"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        {"paging":{"pageIndex":1,"pageSize":500,"total":1},"issues":[{"key":"AZ-77","rule":"python:S3649",
                         "severity":"BLOCKER","component":"coffee:app.py","line":3,"message":"Build the query with parameters.",
                         "type":"VULNERABILITY","status":"OPEN","impacts":[{"softwareQuality":"SECURITY","severity":"HIGH"}]}]}""")));
        SONAR.stubFor(get(urlPathEqualTo("/api/rules/show")).willReturn(aResponse().withHeader("Content-Type", "application/json")
                .withBody("{\"rule\":{\"key\":\"python:S3649\",\"securityStandards\":[\"cwe:89\"]}}")));
        TestHttp a = fx.login(admin);
        assertThat(s.send("PUT", "/api/v1/admin/security/sonarqube", Map.of("baseUrl", "http://127.0.0.1:" + SONAR.port())).status())
                .isEqualTo(403);
        JsonNode sonarView = a.send("PUT", "/api/v1/admin/security/sonarqube", Map.of("baseUrl", "http://127.0.0.1:" + SONAR.port(),
                "token", "squ_test_token")).json();
        assertThat(sonarView.toString()).doesNotContain("squ_test_token").contains("oken");
        Map<String, Object> scope2 = new java.util.HashMap<>(scope);
        scope2.put("targets", List.of(Map.of("type", "SONARQUBE_PROJECT", "ref", "coffee"), Map.of("type", "SOURCE")));
        scope2.put("tools", List.of("SONARQUBE", "TRIVY_SECRET"));
        String scope2Id = s.post(base + "/security/scopes", scope2).json().get("id").asString();
        s.post("/api/v1/security/scopes/" + scope2Id + "/confirm", Map.of());
        JsonNode sonarScan = scan(s, base, "SONARQUBE", null);
        assertThat(sonarScan.get("status").asString()).isEqualTo("INGESTED");
        JsonNode sq = finding(s, base, "python:S3649");
        assertThat(sq.get("cwe").asInt()).isEqualTo(89);
        assertThat(sq.get("severity").asString()).isEqualTo("HIGH");
        assertThat(s.send("POST", base + "/security/scans", Map.of("tool", "ZAP_BASELINE")).json().get("code").asString())
                .as("the new scope replaced the old one").isEqualTo("TOOL_NOT_IN_SCOPE");

        // The Security Assessment Report: only recorded results; tools not run are listed (FR-SCN-008).
        JsonNode report = v.get(base + "/security/report").json();
        Map<String, String> status = new java.util.HashMap<>();
        report.get("tools").forEach(t -> status.put(t.get("tool").asString(), t.get("status").asString()));
        assertThat(status).containsEntry("TRIVY_SECRET", "RAN").containsEntry("ZAP_BASELINE", "RAN")
                .containsEntry("TRIVY_FS", "NOT_RUN").containsEntry("ZAP_ACTIVE", "RAN").containsEntry("SONARQUBE", "RAN")
                .containsEntry("TRIVY_CONFIG", "RAN").containsEntry("DEPENDENCY_CHECK", "RAN").containsEntry("TRIVY_IMAGE", "RAN");
        assertThat(report.get("unconfirmedReviewFindings").findValuesAsString("rule")).containsExactly("review:SSRF");
        assertThat(report.get("findings").findValuesAsString("rule")).contains("review:IDOR").doesNotContain("review:SSRF");
        assertThat(report.get("blockingRelease").toString()).contains(cve.get("key").asString())
                .doesNotContain(secret.get("key").asString());
        String md = v.get(base + "/security/report?format=md").body();
        assertThat(md).contains("# Security Assessment Report").contains("TRIVY_FS | no | not run")
                .contains("AI review findings awaiting confirmation");

        // Open findings for the delivery summary and release; unconfirmed review findings are flagged.
        assertThat(findingService.openFindings(project)).anyMatch(f -> f.key().equals(cve.get("key").asString()) && f.confirmed())
                .anyMatch(f -> f.tool().equals("AI_REVIEW") && !f.confirmed());
    }
}
