package com.aisep.testing.domain;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parsers for the machine-readable reports test runners write (SDD 11.1): JUnit XML (Maven and
 * Gradle Surefire, pytest, jest-junit and others), Playwright JSON and k6 summary JSON. They read
 * untrusted files from the sandbox, so XML is parsed without DTDs or external entities, and only
 * results whose names carry a case tag are returned.
 */
public final class ReportParsers {

    private ReportParsers() {}

    /** Thrown for a report that cannot be read; the run's results are then not taken from it. */
    public static final class UnreadableReport extends Exception {
        public UnreadableReport(String message) {
            super(message);
        }
    }

    // JUnit XML ---------------------------------------------------------------------------------------

    public static List<ParsedResult> junit(InputStream in, String reportFile) throws UnreadableReport {
        Document doc;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            f.setNamespaceAware(false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            doc = b.parse(in);
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new UnreadableReport("not a readable JUnit XML report: " + e.getMessage());
        }
        List<ParsedResult> results = new ArrayList<>();
        NodeList cases = doc.getElementsByTagName("testcase");
        for (int i = 0; i < cases.getLength(); i++) {
            Element tc = (Element) cases.item(i);
            String name = tc.getAttribute("name");
            String classname = tc.getAttribute("classname");
            String status = "PASS";
            String message = "";
            Element failure = child(tc, "failure");
            Element error = child(tc, "error");
            Element skipped = child(tc, "skipped");
            if (failure != null) {
                status = "FAIL";
                message = describe(failure);
            } else if (error != null) {
                status = "FAIL";
                message = "Error: " + describe(error);
            } else if (skipped != null) {
                status = "NOT_RUN";
                message = "Skipped" + (skipped.getAttribute("message").isBlank() ? "" : ": " + skipped.getAttribute("message"));
            }
            Long duration = null;
            try {
                if (!tc.getAttribute("time").isBlank()) {
                    duration = Math.round(Double.parseDouble(tc.getAttribute("time").replace(",", "")) * 1000);
                }
            } catch (NumberFormatException ignored) {
                // a malformed time is not a result
            }
            for (String key : CaseTags.caseKeys(name + " " + classname)) {
                results.add(new ParsedResult(key, (classname.isBlank() ? "" : classname + " › ") + name, status, "", duration,
                        truncate(message), reportFile, Map.of(), null));
            }
        }
        return results;
    }

    private static @Nullable Element child(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTagName().equals(tag)) {
                return e;
            }
        }
        return null;
    }

    private static String describe(Element e) {
        String msg = e.getAttribute("message");
        return msg.isBlank() ? e.getTextContent().strip() : msg;
    }

    // Playwright JSON ---------------------------------------------------------------------------------

    public static List<ParsedResult> playwright(InputStream in, String reportFile, JsonMapper json) throws UnreadableReport {
        JsonNode root;
        try {
            root = json.readTree(in);
        } catch (RuntimeException e) {
            throw new UnreadableReport("not a readable Playwright JSON report: " + e.getMessage());
        }
        if (root == null || !root.has("suites")) {
            throw new UnreadableReport("not a Playwright JSON report (no suites)");
        }
        List<ParsedResult> results = new ArrayList<>();
        for (JsonNode suite : root.get("suites")) {
            playwrightSuite(suite, suite.path("title").asString(""), reportFile, results);
        }
        return results;
    }

    private static void playwrightSuite(JsonNode suite, String path, String reportFile, List<ParsedResult> out) {
        for (JsonNode spec : suite.path("specs")) {
            String title = path + " › " + spec.path("title").asString("");
            for (JsonNode test : spec.path("tests")) {
                String status = switch (test.path("status").asString("")) {
                    case "expected", "flaky" -> "PASS";
                    case "unexpected" -> "FAIL";
                    default -> "NOT_RUN";
                };
                String message = "flaky".equals(test.path("status").asString("")) ? "Passed on retry (flaky)" : "";
                Long duration = null;
                JsonNode results = test.path("results");
                if (results.isArray() && !results.isEmpty()) {
                    JsonNode last = results.get(results.size() - 1);
                    duration = last.path("duration").isNumber() ? last.path("duration").asLong() : null;
                    if ("FAIL".equals(status)) {
                        message = last.path("error").path("message").asString("Failed");
                    }
                    if ("timedOut".equals(last.path("status").asString(""))) {
                        message = "Timed out. " + message;
                    }
                }
                String browser = test.path("projectName").asString("");
                for (String key : CaseTags.caseKeys(title)) {
                    out.add(new ParsedResult(key, title, status, browser, duration, truncate(message), reportFile, Map.of(), null));
                }
            }
        }
        for (JsonNode child : suite.path("suites")) {
            playwrightSuite(child, path + " › " + child.path("title").asString(""), reportFile, out);
        }
    }

    // k6 summary JSON (--summary-export) --------------------------------------------------------------

    /**
     * A k6 summary for one case (the file is named after the case tag). PASS when every threshold
     * held, FAIL when one was crossed; without thresholds the result is measured, no target.
     */
    public static ParsedResult k6(InputStream in, String caseKey, String reportFile, JsonMapper json) throws UnreadableReport {
        JsonNode root;
        try {
            root = json.readTree(in);
        } catch (RuntimeException e) {
            throw new UnreadableReport("not a readable k6 summary: " + e.getMessage());
        }
        if (root == null || !root.path("metrics").isObject()) {
            throw new UnreadableReport("not a k6 summary (no metrics)");
        }
        Map<String, Object> measurements = new LinkedHashMap<>();
        Boolean allMet = null;
        List<String> crossed = new ArrayList<>();
        for (var entry : root.path("metrics").properties()) {
            String metric = entry.getKey();
            JsonNode m = entry.getValue();
            if (metric.contains("{")) {
                continue;
            }
            for (var v : m.properties()) {
                if (v.getValue().isNumber()) {
                    measurements.put(metric + "." + v.getKey(), v.getValue().numberValue());
                }
            }
            if (m.path("thresholds").isObject()) {
                for (var t : m.path("thresholds").properties()) {
                    // In the summary export a threshold's value is true when it was crossed.
                    boolean failed = t.getValue().isBoolean() ? t.getValue().asBoolean() : t.getValue().path("ok").isBoolean()
                            && !t.getValue().path("ok").asBoolean();
                    allMet = (allMet == null || allMet) && !failed;
                    if (failed) {
                        crossed.add(metric + " " + t.getKey());
                    }
                }
            }
        }
        String status = allMet == null ? "NOT_RUN" : allMet ? "PASS" : "FAIL";
        String message = allMet == null ? "Measured, no target"
                : allMet ? "All thresholds met" : "Thresholds crossed: " + String.join(", ", crossed);
        return new ParsedResult(caseKey, "k6 " + CaseTags.tagOf(caseKey), status, "k6", null, message, reportFile, measurements,
                allMet);
    }

    private static String truncate(String s) {
        return s.length() > 4000 ? s.substring(0, 4000) + "…" : s;
    }

    /** Several results for one case in one environment become one: any FAIL fails, else any PASS passes. */
    public static String combine(List<String> statuses) {
        if (statuses.contains("FAIL")) {
            return "FAIL";
        }
        if (statuses.contains("BLOCKED")) {
            return "BLOCKED";
        }
        if (statuses.contains("PASS")) {
            return "PASS";
        }
        return "NOT_RUN";
    }
}
