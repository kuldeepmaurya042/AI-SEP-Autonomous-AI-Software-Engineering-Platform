package com.aisep;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Operation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Source-level rules for requirements that a test can only check by inspection of the code and the
 * delivered configuration (SEC-13, SEC-14, SEC-20, BR-21). Each fails the build when broken.
 */
class SourceRulesTest {

    private static List<Path> files(String root, String... suffixes) throws IOException {
        try (Stream<Path> s = Files.walk(Path.of(root))) {
            return s.filter(Files::isRegularFile).filter(p -> !p.toString().contains("node_modules"))
                    .filter(p -> Arrays.stream(suffixes).anyMatch(x -> p.toString().endsWith(x))).toList();
        }
    }

    @Test
    @Tag("SEC-13")
    void theUiNeverInjectsRawHtmlAndRendersMarkdownWithoutIt() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Path p : files("frontend/src", ".ts", ".tsx")) {
            if (p.toString().contains(".test.")) {
                continue;
            }
            String s = Files.readString(p);
            if (s.contains("dangerouslySetInnerHTML") || s.contains(".innerHTML") || s.contains("rehype-raw")) {
                problems.add(p + ": raw HTML");
            }
            Matcher m = Pattern.compile("<Markdown(?![A-Za-z])([^>]*)>").matcher(s);
            while (m.find()) {
                if (!m.group(1).contains("skipHtml")) {
                    problems.add(p + ": <Markdown> without skipHtml");
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    @Tag("SEC-14")
    void sqlIsBuiltOnlyFromConstantFragmentsWithBoundValues() throws IOException {
        // Concatenation inside jdbc.sql(...) may only add fixed fragments: local variables named in this list are
        // assembled from string literals and allow-listed column names in their methods (reviewed in Phase 6, D-220).
        List<String> allowed = List.of("where", "order", "column", "finished", "RELEASE_COLUMNS", "VERSION_COLUMNS", "COLUMNS", "SELECT");
        Pattern call = Pattern.compile("\\.sql\\(((?:[^()]|\\([^()]*\\))*)\\)");
        Pattern concatenated = Pattern.compile("\\+\\s*([A-Za-z_][A-Za-z0-9_.]*)\\s*(?=\\+|$)|([A-Za-z_][A-Za-z0-9_.]*)\\s*\\+");
        List<String> problems = new ArrayList<>();
        for (Path p : files("src/main/java", ".java")) {
            String s = Files.readString(p);
            Matcher m = call.matcher(s);
            while (m.find()) {
                String arg = m.group(1).replaceAll("\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"").replaceAll("(?s)\"\"\".*?\"\"\"", "\"\"");
                Matcher c = concatenated.matcher(arg);
                while (c.find()) {
                    String id = c.group(1) != null ? c.group(1) : c.group(2);
                    String last = id.contains(".") ? id.substring(id.lastIndexOf('.') + 1) : id;
                    if (!allowed.contains(last) && !last.matches("[A-Z][A-Z0-9_]*")) {
                        problems.add(p.getFileName() + ": " + id);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    @Tag("SEC-20")
    void secretsComeOnlyFromTheEnvironment() throws IOException {
        String defaults = Files.readString(Path.of("src/main/java/com/aisep/ApplicationDefaults.java"));
        for (String mapping : List.of("\"spring.mail.password\", \"${AISEP_SMTP_PASSWORD:}\"",
                "\"aisep.crypto.master-keys\", \"${AISEP_MASTER_KEYS:}\"", "\"aisep.ai.anthropic-api-key\", \"${AISEP_ANTHROPIC_API_KEY:}\"",
                "\"aisep.security.metrics-token\", \"${AISEP_METRICS_TOKEN:}\"")) {
            assertThat(defaults).contains(mapping);
        }
        // The delivered configuration file holds no secret values, only references to the environment.
        List<String> lines = Files.readAllLines(Path.of("deployment/application.yml"));
        List<String> suspicious = lines.stream().map(String::strip).filter(l -> !l.startsWith("#"))
                .filter(l -> l.matches("(?i)(password|secret|api-key|[a-z-]*-key|token|master-keys|metrics-token|anthropic-api-key):\\s*\\S.*")
                        && !l.matches("(?i)[a-z-]+:\\s*\\$\\{[A-Z_]+:?\\}.*") && !l.matches("(?i)[a-z-]+:\\s*file:.*")).toList();
        assertThat(suspicious).as("secret-like keys with values in application.yml").isEmpty();
        assertThat(Files.readString(Path.of("deployment/secrets.env.example"))).doesNotContainPattern("(?m)^AISEP_[A-Z_]+=\\S");
    }

    /**
     * NFR-USE-01: an accessible name is not allowed on a generic element (axe aria-prohibited-attr).
     * A labelled Box, Stack, Paper or Typography needs a role or a semantic component.
     */
    @Test
    @Tag("NFR-USE-01")
    void labelledGenericElementsHaveARole() throws IOException {
        Pattern tag = Pattern.compile("<(Box|Stack|Paper|Typography)\\b[^>]*\\baria-label=[^>]*>", Pattern.DOTALL);
        Pattern semantic = Pattern.compile("\\brole=|component=\"(section|nav|ul|ol|form|table|aside|main|header|footer|h[1-6]|label|button|a)\"");
        List<String> problems = new ArrayList<>();
        for (Path p : files("frontend/src", ".tsx")) {
            if (p.toString().contains(".test.")) {
                continue;
            }
            Matcher m = tag.matcher(Files.readString(p));
            while (m.find()) {
                if (!semantic.matcher(m.group()).find()) {
                    problems.add(p.getFileName() + ": " + m.group().replaceAll("\\s+", " ").substring(0, Math.min(100, m.group().length())));
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** FR-AUD-001: every category of audited event has its event types recorded by the application. */
    @Test
    @Tag("FR-AUD-001")
    void everyRequiredCategoryOfEventIsAudited() throws IOException {
        Map<String, List<String>> categories = new java.util.LinkedHashMap<>();
        categories.put("authentication", List.of("LOGIN_SUCCESS", "LOGIN_FAILURE", "LOGOUT", "MFA_ENROLLED", "MFA_VERIFY_FAILURE",
                "PASSWORD_CHANGED", "PASSWORD_RESET_REQUESTED", "PASSWORD_RESET_COMPLETED"));
        categories.put("user administration", List.of("USER_CREATED", "USER_UPDATED", "USER_PASSWORD_RESET", "USER_MFA_RESET"));
        categories.put("capability changes", List.of("CAPABILITY_GRANTED", "CAPABILITY_REVOKED"));
        categories.put("membership and ownership", List.of("MEMBER_ADDED", "MEMBER_REMOVED", "MEMBER_ROLE_CHANGED",
                "OWNERSHIP_TRANSFER_PROPOSED", "OWNERSHIP_TRANSFERRED", "OWNERSHIP_REASSIGNED"));
        categories.put("opt-in", List.of("OPTIN_REQUESTED", "OPTIN_APPROVED", "OPTIN_REJECTED", "OPTIN_REVOKED"));
        categories.put("approvals and overrides", List.of("APPROVAL_DECIDED", "APPROVAL_POLICY_CHANGED", "ADMIN_OVERRIDE",
                "RELEASE_DEVIATION_RECORDED"));
        categories.put("destructive authorizations", List.of("DESTRUCTIVE_AUTHORIZATION_REQUESTED",
                "DESTRUCTIVE_AUTHORIZATION_APPROVED", "DESTRUCTIVE_AUTHORIZATION_USED"));
        categories.put("repository operations", List.of("SCM_COMMIT", "SCM_PUSH", "SCM_BRANCH_CREATE", "SCM_BRANCH_DELETE",
                "SCM_FORCE_PUSH", "SCM_IMPORT", "SCM_PULL_REQUEST", "SCM_REPOSITORY_LINK"));
        categories.put("job lifecycle", List.of("JOB_SUBMITTED", "JOB_CANCEL_REQUESTED", "JOB_FINISHED"));
        categories.put("permission denials", List.of("ACCESS_DENIED"));
        categories.put("configuration changes", List.of("SETTINGS_CHANGED", "MFA_ENFORCEMENT_CHANGED", "EGRESS_ALLOWLIST_CHANGED",
                "AI_MODEL_UPDATED", "AI_BUDGET_SET", "CREDENTIALS_REENCRYPTED"));
        categories.put("template changes", List.of("DOCUMENT_TEMPLATE_UPLOADED", "DOCUMENT_TEMPLATE_ACTIVATED",
                "DOCUMENT_TEMPLATE_DEACTIVATED", "AGENT_DEFINITION_VERSION_CREATED", "AGENT_DEFINITION_ACTIVATED"));
        categories.put("release package downloads", List.of("RELEASE_PACKAGE_DOWNLOADED"));
        StringBuilder all = new StringBuilder();
        for (Path p : files("src/main/java", ".java")) {
            all.append(Files.readString(p)).append('\n');
        }
        String source = all.toString();
        List<String> missing = new ArrayList<>();
        categories.forEach((category, types) -> types.stream().filter(t -> !source.contains("\"" + t + "\""))
                .forEach(t -> missing.add(category + ": " + t)));
        assertThat(missing).as("audited event types not recorded anywhere").isEmpty();
    }

    @Test
    @Tag("SEC-61")
    void everyFileDownloadIsAnAttachment() throws IOException {
        Pattern method = Pattern.compile("ResponseEntity<(InputStreamResource|byte\\[\\]|StreamingResponseBody|Resource|String)>\\s+(\\w+)\\(");
        List<String> problems = new ArrayList<>();
        int downloads = 0;
        for (Path p : files("src/main/java", "Controller.java")) {
            String s = Files.readString(p);
            Matcher m = method.matcher(s);
            while (m.find()) {
                int end = s.indexOf("\n    }", m.end());
                String body = s.substring(m.end(), end < 0 ? s.length() : end);
                downloads++;
                if (!body.contains("attachment")) {
                    problems.add(p.getFileName() + "." + m.group(2));
                }
            }
        }
        assertThat(downloads).isGreaterThan(10);
        assertThat(problems).as("downloads without Content-Disposition: attachment (nosniff is set on every response)").isEmpty();
    }

    @Test
    @Tag("BR-21")
    void thereIsNoProductionDeployment() throws IOException {
        assertThat(Arrays.stream(Operation.values()).map(Enum::name))
                .noneMatch(n -> n.contains("PROD") || n.equals("DEPLOY") || n.contains("RELEASE_DEPLOY"));
        assertThat(Arrays.stream(Operation.values()).filter(o -> o.name().contains("DEPLOY")).map(Enum::name))
                .containsExactly("TEST_ENV_DEPLOY");
        List<String> problems = new ArrayList<>();
        for (Path p : files("src/main/java", ".java")) {
            String s = Files.readString(p);
            if (s.matches("(?s).*@(Post|Put)Mapping\\(\"[^\"]*(production|prod-deploy)[^\"]*\".*")) {
                problems.add(p.toString());
            }
        }
        assertThat(problems).as("endpoints that deploy to production").isEmpty();
    }
}
