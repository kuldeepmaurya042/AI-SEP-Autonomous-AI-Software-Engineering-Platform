package com.aisep.securitytesting.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.defects.domain.Severity;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Normalization of real tool output (FR-SCN-004). The ZAP, Trivy and Dependency-Check reports in
 * {@code src/test/resources/security} were produced by those tools on the build host: ZAP 2.17.0
 * against a local static site, Trivy 0.76.2 secret and configuration scans of a sample project, and
 * Dependency-Check 13.0.0 with a one-record vulnerability feed that is a labelled test fixture
 * ({@code CVE-2099-0001}, not a real vulnerability). The SonarQube page is written from the documented
 * {@code api/issues/search} response format (no SonarQube server is available here).
 */
class FindingNormalizersTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private InputStream resource(String name) {
        return getClass().getResourceAsStream("/security/" + name);
    }

    @Test
    @Tag("FR-SCN-004")
    void zapAlertsBecomeOneFindingPerAlertAndSite() throws Exception {
        List<NormalizedFinding> f = FindingNormalizers.zap(resource("zap-2.17.0-baseline.json"), "ZAP_BASELINE", json);
        assertThat(f).isNotEmpty();
        NormalizedFinding csp = f.stream().filter(x -> x.ruleId().equals("zap:10038-1")).findFirst().orElseThrow();
        assertThat(csp.title()).isEqualTo("Content Security Policy (CSP) Header Not Set");
        assertThat(csp.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(csp.cwe()).isEqualTo(693);
        assertThat(csp.fingerprint()).isEqualTo("ZAP|10038-1|http://127.0.0.1:8122");
        assertThat(csp.location()).containsKey("instances");
        assertThat(csp.description()).doesNotContain("<p>").contains("Solution:");
        assertThat(f.stream().map(NormalizedFinding::fingerprint).distinct().count()).isEqualTo(f.size());
    }

    @Test
    @Tag("FR-SCN-004")
    void trivySecretsAndFailedMisconfigurationsAreRead_secretValuesAreNot() throws Exception {
        List<NormalizedFinding> f = FindingNormalizers.trivy(resource("trivy-0.76.2-secret-misconfig.json"), "TRIVY_SECRET", json);
        NormalizedFinding secret = f.stream().filter(x -> x.ruleId().equals("github-pat")).findFirst().orElseThrow();
        assertThat(secret.cwe()).isEqualTo(798);
        assertThat(secret.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(secret.location()).containsEntry("target", "config.ini").containsEntry("startLine", 3);
        assertThat(secret.toString()).doesNotContain("ghp_").doesNotContain("****");
        Set<String> misconfig = Set.copyOf(f.stream().filter(x -> x.fingerprint().startsWith("TRIVY|misconfig|"))
                .map(NormalizedFinding::ruleId).toList());
        assertThat(misconfig).contains("DS-0002");
        NormalizedFinding root = f.stream().filter(x -> x.ruleId().equals("DS-0002")).findFirst().orElseThrow();
        assertThat(root.severity()).isEqualTo(Severity.HIGH);
        assertThat(root.location()).containsEntry("target", "Dockerfile");
    }

    @Test
    @Tag("FR-SCN-004")
    void dependencyCheckVulnerabilitiesAreReadPerDependency() throws Exception {
        List<NormalizedFinding> f = FindingNormalizers.dependencyCheck(resource("depcheck-13.0.0-test-fixture.json"),
                "DEPENDENCY_CHECK", json);
        assertThat(f).hasSize(1);
        NormalizedFinding v = f.get(0);
        assertThat(v.ruleId()).isEqualTo("CVE-2099-0001");
        assertThat(v.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(v.cwe()).isEqualTo(22);
        assertThat(v.title()).contains("commons-io");
        assertThat(v.location()).containsEntry("cvssV3", 9.8);
    }

    @Test
    @Tag("FR-SCN-003") @Tag("FR-SCN-004")
    void sonarQubeSecurityIssuesAreReadWithTheRuleCwe() throws Exception {
        String page = """
                {"paging":{"pageIndex":1,"pageSize":500,"total":3},"issues":[
                 {"key":"AZ-1","rule":"java:S3649","severity":"BLOCKER","component":"shop:src/main/java/Shop.java","line":42,
                  "message":"Change this code to not construct SQL queries directly from user-controlled data.",
                  "type":"VULNERABILITY","status":"OPEN","impacts":[{"softwareQuality":"SECURITY","severity":"HIGH"}]},
                 {"key":"AZ-2","rule":"java:S1192","severity":"MINOR","component":"shop:src/main/java/Shop.java","line":7,
                  "message":"Define a constant","type":"CODE_SMELL","status":"OPEN",
                  "impacts":[{"softwareQuality":"MAINTAINABILITY","severity":"LOW"}]},
                 {"key":"AZ-3","rule":"java:S2068","severity":"BLOCKER","component":"shop:src/main/resources/app.properties",
                  "message":"Review this hard-coded password.","type":"VULNERABILITY","status":"OPEN"}]}""";
        String rule = """
                {"rule":{"key":"java:S3649","securityStandards":["owaspTop10:a1","cwe:89","cwe:564"]}}""";
        Integer cwe = FindingNormalizers.sonarRuleCwe(json.readTree(rule));
        assertThat(cwe).isEqualTo(89);
        List<NormalizedFinding> f = FindingNormalizers.sonarQube(json.readTree(page), Map.of("java:S3649", cwe));
        assertThat(f).extracting(NormalizedFinding::ruleId).containsExactly("java:S3649", "java:S2068");
        assertThat(f.get(0).severity()).as("the security impact wins").isEqualTo(Severity.HIGH);
        assertThat(f.get(0).cwe()).isEqualTo(89);
        assertThat(f.get(0).location()).containsEntry("file", "src/main/java/Shop.java").containsEntry("line", 42);
        assertThat(f.get(1).severity()).isEqualTo(Severity.CRITICAL);
        assertThat(f.get(1).fingerprint()).isEqualTo("SONAR|AZ-3");
    }

    @Test
    @Tag("FR-SCN-004")
    void reportsOfTheWrongFormatAreRefused() {
        InputStream junk = new ByteArrayInputStream("{\"hello\":1}".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> FindingNormalizers.zap(junk, "ZAP_BASELINE", json))
                .isInstanceOf(FindingNormalizers.UnreadableReport.class);
        assertThatThrownBy(() -> FindingNormalizers.trivy(new ByteArrayInputStream("not json".getBytes(StandardCharsets.UTF_8)),
                "TRIVY_FS", json)).isInstanceOf(FindingNormalizers.UnreadableReport.class);
        assertThat(FindingNormalizers.cwe("CWE-79")).isEqualTo(79);
        assertThat(FindingNormalizers.cwe("-1")).isNull();
        assertThat(FindingNormalizers.zapRisk(3)).isEqualTo(Severity.HIGH);
    }

    @Test
    @Tag("FR-SCN-001")
    void threatModelsAreChecked() {
        ThreatModel ok = new ThreatModel(List.of(new ThreatModel.Component("API", "REST API", List.of("internet"), List.of(
                new ThreatModel.Threat("SPOOFING", "Stolen session cookie reused", "Short sessions, SameSite", "MITIGATED",
                        List.of("FR-001"), List.of())))));
        assertThat(ok.problems(Set.of("FR-001"))).isEmpty();
        ThreatModel bad = new ThreatModel(List.of(new ThreatModel.Component("API", null, null, List.of(
                new ThreatModel.Threat("PHISHING", "x", null, "MITIGATED", List.of("FR-404"), null))),
                new ThreatModel.Component("api", null, null, List.of())));
        assertThat(bad.problems(Set.of("FR-001"))).anyMatch(p -> p.contains("not a STRIDE category"))
                .anyMatch(p -> p.contains("names its mitigation")).anyMatch(p -> p.contains("FR-404"))
                .anyMatch(p -> p.contains("appears twice"));
    }
}
