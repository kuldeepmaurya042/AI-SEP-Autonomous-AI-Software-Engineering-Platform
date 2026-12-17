package com.aisep.testing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Report parsing, case tags, NFR targets and environment descriptors (FR-TST-004..008, BR-30, SDD 9.5). */
@Tag("BR-30") @Tag("FR-TST-005") @Tag("FR-TST-007")
class TestingDomainTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ByteArrayInputStream in(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void caseTagsAreFoundInTestNames() {
        assertThat(CaseTags.caseKeys("test_login AISEP-TC-0001 and [AISEP-TC-0012]")).containsExactly("TC-0001", "TC-0012");
        assertThat(CaseTags.caseKeys("@AISEP-TC-123456 x")).containsExactly("TC-123456");
        assertThat(CaseTags.caseKeys("TC-0001 without prefix")).isEmpty();
    }

    @Test
    void junitResultsMapToStatusesAndOnlyTaggedTestsCount() throws Exception {
        String xml = """
                <?xml version="1.0"?>
                <testsuites><testsuite name="s" tests="5">
                  <testcase classname="shop.LoginTest" name="logs in AISEP-TC-0001" time="0.25"/>
                  <testcase classname="shop.LoginTest" name="rejects bad password AISEP-TC-0002" time="1.5">
                    <failure message="expected 401 but was 200">trace</failure></testcase>
                  <testcase classname="shop.LoginTest" name="crashes AISEP-TC-0003"><error message="NPE"/></testcase>
                  <testcase classname="shop.LoginTest" name="later AISEP-TC-0004"><skipped message="not yet"/></testcase>
                  <testcase classname="shop.Other" name="untagged"/>
                </testsuite></testsuites>""";
        List<ParsedResult> r = ReportParsers.junit(in(xml), "reports/junit/TEST.xml");
        assertThat(r).extracting(ParsedResult::caseKey).containsExactly("TC-0001", "TC-0002", "TC-0003", "TC-0004");
        assertThat(r).extracting(ParsedResult::status).containsExactly("PASS", "FAIL", "FAIL", "NOT_RUN");
        assertThat(r.get(0).durationMs()).isEqualTo(250L);
        assertThat(r.get(1).message()).isEqualTo("expected 401 but was 200");
        assertThat(r.get(2).message()).startsWith("Error: NPE");
        assertThat(r.get(3).message()).isEqualTo("Skipped: not yet");
    }

    @Test
    void junitReportsWithDoctypesOrGarbageAreRefused() {
        String xxe = """
                <?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
                <testsuite><testcase name="AISEP-TC-0001 &e;"/></testsuite>""";
        assertThatThrownBy(() -> ReportParsers.junit(in(xxe), "r.xml")).isInstanceOf(ReportParsers.UnreadableReport.class);
        assertThatThrownBy(() -> ReportParsers.junit(in("not xml"), "r.xml")).isInstanceOf(ReportParsers.UnreadableReport.class);
    }

    @Test
    void playwrightResultsCarryTheBrowser() throws Exception {
        String report = """
                {"suites":[{"title":"shop.spec.js","specs":[],"suites":[{"title":"checkout","suites":[],"specs":[
                  {"title":"pays AISEP-TC-0007","tests":[
                    {"projectName":"chromium","status":"expected","results":[{"status":"passed","duration":812}]},
                    {"projectName":"firefox","status":"unexpected","results":[{"status":"failed","duration":90,
                      "error":{"message":"Locator not found"}}]},
                    {"projectName":"webkit","status":"skipped","results":[]}]},
                  {"title":"flaky AISEP-TC-0008","tests":[{"projectName":"chromium","status":"flaky","results":[
                    {"status":"failed"},{"status":"passed","duration":5}]}]}]}]}]}""";
        List<ParsedResult> r = ReportParsers.playwright(in(report), "reports/playwright.json", JSON);
        assertThat(r).extracting(ParsedResult::environment).containsExactly("chromium", "firefox", "webkit", "chromium");
        assertThat(r).extracting(ParsedResult::status).containsExactly("PASS", "FAIL", "NOT_RUN", "PASS");
        assertThat(r.get(1).message()).isEqualTo("Locator not found");
        assertThat(r.get(3).message()).contains("flaky");
        assertThat(r.get(0).testName()).isEqualTo("shop.spec.js › checkout › pays AISEP-TC-0007");
        assertThatThrownBy(() -> ReportParsers.playwright(in("{}"), "x", JSON)).isInstanceOf(ReportParsers.UnreadableReport.class);
    }

    @Test
    void k6ThresholdsDecideAndAMissingTargetIsMeasuredOnly() throws Exception {
        // Format checked against k6 v1.3.0 --summary-export: a threshold's value is true when it was crossed.
        String met = """
                {"metrics":{"http_req_duration":{"avg":12.5,"p(95)":40.1,"thresholds":{"p(95)<500":false}},
                 "http_req_duration{expected_response:true}":{"avg":1},"http_reqs":{"count":50,"rate":9.8}}}""";
        ParsedResult ok = ReportParsers.k6(in(met), "TC-0009", "reports/k6/AISEP-TC-0009.json", JSON);
        assertThat(ok.status()).isEqualTo("PASS");
        assertThat(ok.thresholdsMet()).isTrue();
        assertThat(ok.measurements()).containsKeys("http_req_duration.p(95)", "http_reqs.rate").doesNotContainKey(
                "http_req_duration{expected_response:true}.avg");
        String crossed = "{\"metrics\":{\"http_req_duration\":{\"p(95)\":900,\"thresholds\":{\"p(95)<500\":true}}}}";
        ParsedResult bad = ReportParsers.k6(in(crossed), "TC-0009", "f", JSON);
        assertThat(bad.status()).isEqualTo("FAIL");
        assertThat(bad.message()).contains("http_req_duration p(95)<500");
        ParsedResult none = ReportParsers.k6(in("{\"metrics\":{\"http_reqs\":{\"count\":3}}}"), "TC-0009", "f", JSON);
        assertThat(none.status()).isEqualTo("NOT_RUN");
        assertThat(none.thresholdsMet()).isNull();
        assertThat(none.message()).isEqualTo("Measured, no target");
        assertThat(ReportParsers.combine(List.of("PASS", "FAIL"))).isEqualTo("FAIL");
        assertThat(ReportParsers.combine(List.of("PASS", "NOT_RUN"))).isEqualTo("PASS");
        assertThat(ReportParsers.combine(List.of())).isEqualTo("NOT_RUN");
    }

    @Test
    void nfrTargetsBecomeK6ThresholdsAndMustBeStatedInTheRequirement() {
        NfrTarget p95 = new NfrTarget("NFR-001", "response_time_p95_ms", "<", new BigDecimal("500"));
        assertThat(p95.k6Metric()).isEqualTo("http_req_duration");
        assertThat(p95.k6Expression()).isEqualTo("p(95)<500");
        assertThat(p95.statedIn("95% of searches answer within 500 ms.")).isTrue();
        assertThat(p95.statedIn("95% of searches answer within 1500 ms.")).isFalse();
        assertThat(p95.statedIn("within 500.5 ms")).isFalse();
        NfrTarget errors = new NfrTarget("NFR-002", "error_rate_percent", "<=", new BigDecimal("1"));
        assertThat(errors.k6Expression()).isEqualTo("rate<=0.01");
        assertThat(new NfrTarget("NFR-3", "throughput_rps", ">=", new BigDecimal("1000")).statedIn("at least 1,000 requests/s"))
                .isTrue();
        assertThatThrownBy(() -> new NfrTarget("N", "cpu", "<", BigDecimal.ONE)).hasMessageContaining("Unknown metric");
        assertThatThrownBy(() -> new NfrTarget("N", "throughput_rps", "==", BigDecimal.ONE)).hasMessageContaining("Operator");
    }

    @Test
    void environmentDescriptorsAreValidatedAndTurnedIntoServiceCommands() throws Exception {
        TestEnvironmentDescriptor d = TestEnvironmentDescriptor.parse("""
                baseUrl: http://web:8080/app
                services:
                  - name: web
                    profile: static-web
                    root: site
                    port: 8080
                  - name: api
                    profile: java-jar
                    port: 9090
                    build: ["mvn -q -o package"]
                    artifact: target/app.jar
                    env: {SERVER_PORT: "9090"}
                    startupTimeoutSeconds: 120
                """);
        assertThat(d.baseUrl()).isEqualTo("http://web:8080/app");
        assertThat(d.services().get(0).imageName()).isEqualTo("node");
        assertThat(d.services().get(0).commands().get(1)).isEqualTo("exec node /tmp/aisep-static.js 'site' 8080");
        assertThat(d.services().get(1).commands()).containsExactly("mvn -q -o package", "exec java -jar 'target/app.jar'");
        assertThat(d.services().get(1).startupTimeoutSeconds()).isEqualTo(120);
        for (String bad : List.of("services: []", "baseUrl: http://db:1\nservices:\n  - {name: web, profile: node-app, port: 3000, start: x}",
                "services:\n  - {name: Web, profile: node-app, port: 3000, start: x}",
                "services:\n  - {name: web, profile: docker, port: 3000}",
                "services:\n  - {name: web, profile: node-app, port: 80, start: x}",
                "services:\n  - {name: web, profile: java-jar, port: 3000}",
                "services:\n  - {name: db, profile: service, port: 5432, start: x}",
                "services:\n  - {name: web, profile: node-app, port: 3000, start: x, privileged: true}",
                "!!javax.script.ScriptEngineManager [!!java.net.URLClassLoader [[!!java.net.URL [\"http://x\"]]]]",
                "a: &a [1]\nb: *a\nservices: 1")) {
            assertThatThrownBy(() -> TestEnvironmentDescriptor.parse(bad)).as(bad)
                    .isInstanceOf(TestEnvironmentDescriptor.InvalidDescriptor.class);
        }
    }

    @Test
    void categoriesKnowWhichAreMeasured() {
        assertThat(TestCategory.PERFORMANCE.measured()).isTrue();
        assertThat(TestCategory.COMPATIBILITY.measured()).isFalse();
        assertThat(TestCategory.COMPATIBILITY.nonFunctional()).isTrue();
        assertThat(TestCategory.BOUNDARY.nonFunctional()).isFalse();
        assertThat(TestCategory.values()).hasSize(16);
    }
}
