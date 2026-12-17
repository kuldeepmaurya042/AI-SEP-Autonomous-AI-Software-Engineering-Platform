package com.aisep;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Build rules from the definition of done: no placeholder code, no field injection, no
 * hard-coded secrets in main sources (master spec §1, §23).
 */
@Tag("NFR-MNT-03")
class CodeRulesTest {

    private static final Path MAIN = Path.of("src/main/java");

    private static List<String> violations(Pattern pattern) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    if (pattern.matcher(lines.get(i)).find()) {
                        found.add(MAIN.relativize(file) + ":" + (i + 1) + ": " + lines.get(i).trim());
                    }
                }
            }
        }
        return found;
    }

    @Test
    void noPlaceholderCode() throws IOException {
        assertThat(violations(Pattern.compile("\\b(TODO|FIXME|XXX)\\b|not yet implemented|Not implemented")))
                .isEmpty();
    }

    @Test
    void noFieldInjection() throws IOException {
        assertThat(violations(Pattern.compile("^\\s*@Autowired\\s*$|@Autowired\\s+(private|protected)")))
                .isEmpty();
    }

    @Test
    void noHardCodedCredentials() throws IOException {
        assertThat(violations(Pattern.compile(
                        "(?i)\\b(password|secret|api[_-]?key)\\w*\\s*=\\s*\"[^\"]{6,}\"\\s*;|sk-ant-[A-Za-z0-9]|ghp_[A-Za-z0-9]{10}")))
                .isEmpty();
    }

    /** Vendor types stay inside the provider adapter (FR-AI-001). */
    @Test
    @Tag("FR-AI-001")
    void anthropicTypesAppearOnlyInTheProviderAdapter() throws IOException {
        assertThat(violations(Pattern.compile("^import com\\.anthropic\\.")))
                .allMatch(v -> v.startsWith("com/aisep/ai/infrastructure/ClaudeAIProvider.java:"), "only the Claude adapter")
                .isNotEmpty();
    }

    /** Model identifiers are data (FR-AI-005): no model name literals in main sources. */
    @Test
    @Tag("FR-AI-005")
    void noModelIdentifiersInCode() throws IOException {
        assertThat(violations(Pattern.compile("\"claude-[a-z0-9.-]+\"|Model\\.CLAUDE_"))).isEmpty();
    }
}
