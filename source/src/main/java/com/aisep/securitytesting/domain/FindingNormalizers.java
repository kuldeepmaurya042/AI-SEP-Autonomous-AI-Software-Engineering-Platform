package com.aisep.securitytesting.domain;

import com.aisep.defects.domain.Severity;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns each tool's native report into findings (FR-SCN-004; SDD 11.3 {@code FindingNormalizer}):
 * ZAP traditional JSON, Trivy JSON, Dependency-Check JSON and SonarQube's {@code api/issues/search}
 * pages. Only what the report says is used; secret values are never copied (Trivy masks them and
 * only the rule and line are kept).
 */
public final class FindingNormalizers {

    /** The report is not of the expected format. */
    public static final class UnreadableReport extends Exception {
        public UnreadableReport(String message) {
            super(message);
        }
    }

    private static final Pattern CWE = Pattern.compile("(?i)cwe[-:]?\\s*(\\d{1,5})");

    private FindingNormalizers() {}

    private static JsonNode read(InputStream in, JsonMapper json) throws UnreadableReport {
        try {
            return json.readTree(in.readAllBytes());
        } catch (IOException | RuntimeException e) {
            throw new UnreadableReport("is not valid JSON");
        }
    }

    static @Nullable Integer cwe(@Nullable String text) {
        if (text == null) {
            return null;
        }
        Matcher m = CWE.matcher(text);
        if (m.find()) {
            int v = Integer.parseInt(m.group(1));
            return v > 0 ? v : null;
        }
        if (text.matches("\\d{1,5}")) {
            int v = Integer.parseInt(text);
            return v > 0 ? v : null;
        }
        return null;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isMissingNode() || v.isNull() ? "" : v.isString() ? v.asString() : v.toString();
    }

    private static String stripHtml(String s) {
        return s.replaceAll("<[^>]+>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").strip();
    }

    // ZAP -------------------------------------------------------------------------------------------

    static Severity zapRisk(int riskcode) {
        return switch (riskcode) {
            case 3 -> Severity.HIGH;
            case 2 -> Severity.MEDIUM;
            case 1 -> Severity.LOW;
            default -> Severity.INFORMATIONAL;
        };
    }

    /** ZAP's traditional-json report: one finding per alert type and site, with up to ten instances. */
    public static List<NormalizedFinding> zap(InputStream in, String tool, JsonMapper json) throws UnreadableReport {
        JsonNode root = read(in, json);
        if (!root.path("site").isArray()) {
            throw new UnreadableReport("has no 'site' list (expected ZAP's traditional-json report)");
        }
        List<NormalizedFinding> out = new ArrayList<>();
        for (JsonNode site : root.path("site")) {
            String siteName = text(site, "@name");
            for (JsonNode a : site.path("alerts")) {
                String ref = text(a, "alertRef").isEmpty() ? text(a, "pluginid") : text(a, "alertRef");
                List<Map<String, String>> instances = new ArrayList<>();
                for (JsonNode i : a.path("instances")) {
                    if (instances.size() == 10) {
                        break;
                    }
                    Map<String, String> m = new LinkedHashMap<>();
                    m.put("uri", text(i, "uri"));
                    m.put("method", text(i, "method"));
                    if (!text(i, "param").isEmpty()) {
                        m.put("param", text(i, "param"));
                    }
                    instances.add(m);
                }
                Map<String, Object> location = new LinkedHashMap<>();
                location.put("site", siteName);
                location.put("instances", instances);
                location.put("count", a.path("count").asInt(instances.size()));
                String desc = stripHtml(text(a, "desc"));
                String solution = stripHtml(text(a, "solution"));
                out.add(new NormalizedFinding(tool, "zap:" + ref, text(a, "name").isEmpty() ? text(a, "alert") : text(a, "name"),
                        desc + (solution.isEmpty() ? "" : "\n\nSolution: " + solution), cwe(text(a, "cweid")),
                        zapRisk(a.path("riskcode").asInt(0)), location, "ZAP|" + ref + "|" + siteName));
            }
        }
        return out;
    }

    // Trivy -----------------------------------------------------------------------------------------

    static Severity trivySeverity(String s) {
        return switch (s.toUpperCase(Locale.ROOT)) {
            case "CRITICAL" -> Severity.CRITICAL;
            case "HIGH" -> Severity.HIGH;
            case "MEDIUM" -> Severity.MEDIUM;
            case "LOW" -> Severity.LOW;
            default -> Severity.INFORMATIONAL;
        };
    }

    /** Trivy's JSON report: vulnerabilities, failed misconfigurations and secrets per target. */
    public static List<NormalizedFinding> trivy(InputStream in, String tool, JsonMapper json) throws UnreadableReport {
        JsonNode root = read(in, json);
        if (!root.has("SchemaVersion") && !root.has("Results")) {
            throw new UnreadableReport("is not a Trivy JSON report");
        }
        List<NormalizedFinding> out = new ArrayList<>();
        for (JsonNode r : root.path("Results")) {
            String target = text(r, "Target");
            for (JsonNode v : r.path("Vulnerabilities")) {
                String id = text(v, "VulnerabilityID");
                Integer cwe = v.path("CweIDs").isArray() && !v.path("CweIDs").isEmpty() ? cwe(v.path("CweIDs").get(0).asString())
                        : null;
                Map<String, Object> loc = new LinkedHashMap<>();
                loc.put("target", target);
                loc.put("package", text(v, "PkgName"));
                loc.put("installedVersion", text(v, "InstalledVersion"));
                if (!text(v, "FixedVersion").isEmpty()) {
                    loc.put("fixedVersion", text(v, "FixedVersion"));
                }
                if (!text(v, "PrimaryURL").isEmpty()) {
                    loc.put("reference", text(v, "PrimaryURL"));
                }
                String title = text(v, "Title").isEmpty() ? id : id + ": " + text(v, "Title");
                out.add(new NormalizedFinding(tool, id, title + " (" + text(v, "PkgName") + " " + text(v, "InstalledVersion") + ")",
                        text(v, "Description"), cwe, trivySeverity(text(v, "Severity")), loc,
                        "TRIVY|vuln|" + target + "|" + text(v, "PkgName") + "|" + id));
            }
            for (JsonNode m : r.path("Misconfigurations")) {
                if (!"FAIL".equalsIgnoreCase(text(m, "Status"))) {
                    continue;
                }
                String id = text(m, "ID").isEmpty() ? text(m, "AVDID") : text(m, "ID");
                Map<String, Object> loc = new LinkedHashMap<>();
                loc.put("target", target);
                JsonNode cause = m.path("CauseMetadata");
                if (cause.path("StartLine").asInt(0) > 0) {
                    loc.put("startLine", cause.path("StartLine").asInt());
                    loc.put("endLine", cause.path("EndLine").asInt());
                }
                String desc = text(m, "Description") + (text(m, "Message").isEmpty() ? "" : "\n\n" + text(m, "Message"))
                        + (text(m, "Resolution").isEmpty() ? "" : "\n\nResolution: " + text(m, "Resolution"));
                out.add(new NormalizedFinding(tool, id, id + ": " + text(m, "Title"), desc, null, trivySeverity(text(m, "Severity")),
                        loc, "TRIVY|misconfig|" + target + "|" + id));
            }
            for (JsonNode s : r.path("Secrets")) {
                Map<String, Object> loc = new LinkedHashMap<>();
                loc.put("target", target);
                loc.put("startLine", s.path("StartLine").asInt());
                loc.put("endLine", s.path("EndLine").asInt());
                out.add(new NormalizedFinding(tool, text(s, "RuleID"), "Secret in source: " + text(s, "Title") + " (" + target + ")",
                        "Category " + text(s, "Category") + ". The value is not copied into AI-SEP; see the file at the line given.",
                        798, trivySeverity(text(s, "Severity")), loc,
                        "TRIVY|secret|" + target + "|" + text(s, "RuleID") + "|" + s.path("StartLine").asInt()));
            }
        }
        return out;
    }

    // Dependency-Check ------------------------------------------------------------------------------

    static Severity dcSeverity(JsonNode v) {
        String s = text(v, "severity").toUpperCase(Locale.ROOT);
        if (s.isEmpty() && v.path("cvssv3").path("baseSeverity").isString()) {
            s = v.path("cvssv3").path("baseSeverity").asString().toUpperCase(Locale.ROOT);
        }
        return switch (s) {
            case "CRITICAL" -> Severity.CRITICAL;
            case "HIGH" -> Severity.HIGH;
            case "MEDIUM", "MODERATE" -> Severity.MEDIUM;
            case "LOW" -> Severity.LOW;
            default -> Severity.INFORMATIONAL;
        };
    }

    /** Dependency-Check's JSON report: one finding per vulnerable dependency and vulnerability. */
    public static List<NormalizedFinding> dependencyCheck(InputStream in, String tool, JsonMapper json) throws UnreadableReport {
        JsonNode root = read(in, json);
        if (!root.path("dependencies").isArray()) {
            throw new UnreadableReport("has no 'dependencies' list (expected Dependency-Check's JSON report)");
        }
        List<NormalizedFinding> out = new ArrayList<>();
        for (JsonNode d : root.path("dependencies")) {
            String file = text(d, "fileName");
            String pkg = d.path("packages").isArray() && !d.path("packages").isEmpty() ? text(d.path("packages").get(0), "id") : "";
            String path = text(d, "filePath").replaceFirst("^/workspace/src/?", "");
            for (JsonNode v : d.path("vulnerabilities")) {
                String id = text(v, "name");
                Integer cwe = v.path("cwes").isArray() && !v.path("cwes").isEmpty() ? cwe(v.path("cwes").get(0).asString()) : null;
                Map<String, Object> loc = new LinkedHashMap<>();
                loc.put("file", path.isEmpty() ? file : path);
                if (!pkg.isEmpty()) {
                    loc.put("package", pkg);
                }
                if (v.path("cvssv3").path("baseScore").isNumber()) {
                    loc.put("cvssV3", v.path("cvssv3").path("baseScore").asDouble());
                }
                out.add(new NormalizedFinding(tool, id, id + " in " + (pkg.isEmpty() ? file : pkg), text(v, "description"), cwe,
                        dcSeverity(v), loc, "DC|" + (pkg.isEmpty() ? file : pkg) + "|" + id));
            }
        }
        return out;
    }

    // SonarQube -------------------------------------------------------------------------------------

    static Severity sonarSeverity(JsonNode issue) {
        for (JsonNode impact : issue.path("impacts")) {
            if ("SECURITY".equals(text(impact, "softwareQuality"))) {
                return switch (text(impact, "severity")) {
                    case "BLOCKER" -> Severity.CRITICAL;
                    case "HIGH" -> Severity.HIGH;
                    case "MEDIUM" -> Severity.MEDIUM;
                    case "LOW" -> Severity.LOW;
                    default -> Severity.INFORMATIONAL;
                };
            }
        }
        return switch (text(issue, "severity")) {
            case "BLOCKER" -> Severity.CRITICAL;
            case "CRITICAL" -> Severity.HIGH;
            case "MAJOR" -> Severity.MEDIUM;
            case "MINOR" -> Severity.LOW;
            default -> Severity.INFORMATIONAL;
        };
    }

    /** True when SonarQube classifies the issue as a security issue (type VULNERABILITY or a SECURITY impact). */
    public static boolean sonarSecurity(JsonNode issue) {
        if ("VULNERABILITY".equals(text(issue, "type"))) {
            return true;
        }
        for (JsonNode impact : issue.path("impacts")) {
            if ("SECURITY".equals(text(impact, "softwareQuality"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * One page of SonarQube's {@code api/issues/search}; {@code ruleCwe} maps rule keys to the CWE
     * from {@code api/rules/show} security standards.
     */
    public static List<NormalizedFinding> sonarQube(JsonNode page, Map<String, Integer> ruleCwe) throws UnreadableReport {
        if (!page.path("issues").isArray()) {
            throw new UnreadableReport("has no 'issues' list (expected SonarQube api/issues/search)");
        }
        List<NormalizedFinding> out = new ArrayList<>();
        for (JsonNode i : page.path("issues")) {
            if (!sonarSecurity(i)) {
                continue;
            }
            String component = text(i, "component");
            Map<String, Object> loc = new LinkedHashMap<>();
            loc.put("file", component.contains(":") ? component.substring(component.indexOf(':') + 1) : component);
            if (i.path("line").asInt(0) > 0) {
                loc.put("line", i.path("line").asInt());
            }
            loc.put("sonarIssue", text(i, "key"));
            String rule = text(i, "rule");
            out.add(new NormalizedFinding("SONARQUBE", rule, text(i, "message"), "SonarQube rule " + rule + " (" + text(i, "type")
                    + ", status " + text(i, "status") + ").", ruleCwe.get(rule), sonarSeverity(i), loc, "SONAR|" + text(i, "key")));
        }
        return out;
    }

    /** The first CWE in a rule's security standards ({@code "cwe:89"}). */
    public static @Nullable Integer sonarRuleCwe(JsonNode ruleShow) {
        for (JsonNode s : ruleShow.path("rule").path("securityStandards")) {
            Integer c = s.asString("").startsWith("cwe:") ? cwe(s.asString()) : null;
            if (c != null) {
                return c;
            }
        }
        return null;
    }
}
