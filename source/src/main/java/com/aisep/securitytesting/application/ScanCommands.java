package com.aisep.securitytesting.application;

import com.aisep.securitytesting.domain.ScanTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fixed command lines for each scanner (SDD 11.3). They are written by the platform, never by a
 * model, and run inside the scanner's sandbox image against the project's own sandbox targets:
 * the read-only source at {@code /workspace/src}, an image archive at {@code /workspace/image}, or
 * the project's test environment on the run's private network. Reports go to
 * {@code /workspace/reports}; nothing is downloaded at run time.
 */
final class ScanCommands {

    static final String ZAP_REPORT = "reports/zap-report.json";
    static final String TRIVY_REPORT = "reports/trivy.json";
    static final String DC_REPORT = "reports/depcheck/dependency-check-report.json";

    private static final String TRIVY_FLAGS = "--skip-db-update --skip-java-db-update --skip-check-update --offline-scan "
            + "--cache-dir /workspace/work/trivy-cache --format json --exit-code 0 -q";

    private ScanCommands() {}

    /** The report file each tool writes. */
    static String report(ScanTool tool) {
        return switch (tool.family()) {
            case "ZAP" -> ZAP_REPORT;
            case "TRIVY" -> TRIVY_REPORT;
            case "DEPENDENCY_CHECK" -> DC_REPORT;
            default -> throw new IllegalArgumentException("No report file for " + tool);
        };
    }

    private static String trivyCache() {
        return "mkdir -p /workspace/reports /workspace/work/trivy-cache && "
                + "if [ -f /opt/trivy-cache/db/trivy.db ]; then cp -a /opt/trivy-cache/. /workspace/work/trivy-cache/; fi";
    }

    private static String needTrivyDb() {
        return "test -f /workspace/work/trivy-cache/db/trivy.db || { echo 'AISEP: no Trivy vulnerability database in the "
                + "scanner image; an administrator rebuilds it with one (deployment/images/trivy/prepare.sh)'; exit 3; }";
    }

    /** Trivy filesystem (vulnerabilities), configuration and secret scans of the source snapshot. */
    static List<String> trivySource(ScanTool tool) {
        String scanner = switch (tool) {
            case TRIVY_FS -> "vuln";
            case TRIVY_CONFIG -> "misconfig";
            case TRIVY_SECRET -> "secret";
            default -> throw new IllegalArgumentException(tool.name());
        };
        List<String> out = new ArrayList<>();
        out.add(trivyCache());
        if (tool == ScanTool.TRIVY_FS) {
            out.add(needTrivyDb());
        }
        out.add("trivy fs --scanners " + scanner + " " + TRIVY_FLAGS + " -o /workspace/" + TRIVY_REPORT + " /workspace/src");
        return out;
    }

    /** Trivy scan of a registered image's archive; secrets are always scanned, vulnerabilities when a database is present. */
    static List<String> trivyImage() {
        return List.of(trivyCache(),
                "if [ -f /workspace/work/trivy-cache/db/trivy.db ]; then S=vuln,secret; else S=secret; echo 'AISEP: no Trivy "
                        + "vulnerability database in the scanner image; vulnerabilities not scanned, secrets scanned'; fi; "
                        + "trivy image --input /workspace/image/image.tar --scanners \"$S\" " + TRIVY_FLAGS + " -o /workspace/"
                        + TRIVY_REPORT);
    }

    /** Dependency-Check of the source snapshot, on a writable copy of the image's vulnerability data. */
    static List<String> dependencyCheck(String projectLabel) {
        String name = projectLabel.replaceAll("[^A-Za-z0-9 ._-]", "_");
        return List.of(
                "mkdir -p /workspace/reports/depcheck /workspace/work/dc-data",
                "test -f /opt/dependency-check/data/odc.mv.db || { echo 'AISEP: no Dependency-Check vulnerability data in the "
                        + "scanner image; an administrator rebuilds it with NVD data (deployment/images/depcheck/prepare.sh)'; "
                        + "exit 3; }",
                "cp -a /opt/dependency-check/data/. /workspace/work/dc-data/",
                "/opt/dependency-check/bin/dependency-check.sh --noupdate --disableVersionCheck --data /workspace/work/dc-data "
                        + "-s /workspace/src -o /workspace/reports/depcheck -f JSON --project '" + name + "' --disableOssIndex "
                        + "--disableCentral --disableRetireJs --disableHostedSuppressions --disableKnownExploited "
                        + "--disableNodeAudit --disableYarnAudit --disablePnpmAudit");
    }

    /**
     * A ZAP automation plan for the project's test environment at {@code baseUrl}: spider and passive
     * checks (baseline), plus ZAP's active checks for {@code ZAP_ACTIVE}, limited to that base URL.
     * The plan is JSON, which ZAP reads as YAML.
     */
    static String zapPlan(JsonMapper json, String baseUrl, boolean active, int activeMinutes) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("name", "target");
        context.put("urls", List.of(baseUrl));
        context.put("includePaths", List.of(Pattern.quote(baseUrl) + ".*"));
        List<Map<String, Object>> jobs = new ArrayList<>();
        jobs.add(Map.of("type", "spider", "parameters", Map.of("maxDuration", 2)));
        jobs.add(Map.of("type", "passiveScan-wait", "parameters", Map.of("maxDuration", 5)));
        if (active) {
            jobs.add(Map.of("type", "activeScan", "parameters", Map.of("maxRuleDurationInMins", 1, "maxScanDurationInMins",
                    activeMinutes)));
        }
        jobs.add(Map.of("type", "report", "parameters", Map.of("template", "traditional-json", "reportDir", "/workspace/reports",
                "reportFile", "zap-report.json")));
        return json.writeValueAsString(Map.of("env", Map.of("contexts", List.of(context), "parameters",
                Map.of("failOnError", true, "progressToStdout", true)), "jobs", jobs));
    }

    /**
     * ZAP commands; with {@code authHeader} the scan sends that header to the environment's host, the
     * value read from the run's private input folder so it never appears in commands or logs.
     */
    static List<String> zap(String plan, @Nullable String authHeader, @Nullable String host) {
        List<String> out = new ArrayList<>();
        out.add("mkdir -p /workspace/reports /workspace/work");
        out.add("cat > /workspace/work/zap-plan.yaml <<'AISEP_PLAN'\n" + plan + "\nAISEP_PLAN");
        String prefix = "";
        if (authHeader != null && host != null) {
            prefix = "export ZAP_AUTH_HEADER='" + authHeader + "' ZAP_AUTH_HEADER_SITE='" + host + "'; "
                    + "export ZAP_AUTH_HEADER_VALUE=\"$(cat /workspace/scanauth/value)\"; ";
        }
        out.add(prefix + "zap-auto /workspace/work/zap-plan.yaml");
        return out;
    }
}
