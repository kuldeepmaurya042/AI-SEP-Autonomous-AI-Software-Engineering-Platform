package com.aisep.licensing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Generates the third-party licence report shipped in {@code LICENSES/} and enforces NFR-LIC-01: no
 * GPL or AGPL component in the JAR. Inputs are the Maven runtime dependency list written by the
 * dependency plugin (licences read from each artifact's POM and its parents) and the frontend's
 * production npm packages (licences from each package's own {@code package.json}). Output:
 * {@code target/licences/THIRD-PARTY-LICENSES.md} and {@code .csv}, copied into the delivery package.
 */
class LicenceReportTest {

    /** Components offered under a choice of licences: the non-GPL option applies (recorded in the report). */
    static final Pattern GPL = Pattern.compile("(?<![A-Z])A?GPL|GNU (AFFERO )?GENERAL PUBLIC", Pattern.CASE_INSENSITIVE);
    static final Pattern CLASSPATH_EXCEPTION = Pattern.compile("classpath[- ]exception|\\bCPE\\b|CDDL|EPL|Eclipse Public|MIT|Apache|BSD",
            Pattern.CASE_INSENSITIVE);

    record Component(String ecosystem, String name, String version, List<String> licences) {
        String licenceText() {
            return licences.isEmpty() ? "UNKNOWN" : String.join(" OR ", licences);
        }
    }

    static final Path REPO = Path.of(System.getProperty("maven.repo.local",
            System.getProperty("user.home") + "/.m2/repository"));

    private static Document xml(Path p) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        f.setNamespaceAware(false);
        return f.newDocumentBuilder().parse(p.toFile());
    }

    private static String child(Element e, String name) {
        NodeList l = e.getChildNodes();
        for (int i = 0; i < l.getLength(); i++) {
            if (l.item(i) instanceof Element c && c.getTagName().equals(name)) {
                return c.getTextContent().trim();
            }
        }
        return "";
    }

    private static Element childElement(Element e, String name) {
        NodeList l = e.getChildNodes();
        for (int i = 0; i < l.getLength(); i++) {
            if (l.item(i) instanceof Element c && c.getTagName().equals(name)) {
                return c;
            }
        }
        return null;
    }

    /** Licences declared by a POM, following parents until one declares them. */
    static List<String> pomLicences(Path pom) throws Exception {
        for (int depth = 0; depth < 10 && pom != null && Files.exists(pom); depth++) {
            Element root = xml(pom).getDocumentElement();
            Element licences = childElement(root, "licenses");
            if (licences != null) {
                List<String> out = new ArrayList<>();
                NodeList l = licences.getElementsByTagName("license");
                for (int i = 0; i < l.getLength(); i++) {
                    String name = child((Element) l.item(i), "name");
                    if (!name.isBlank()) {
                        out.add(name.replaceAll("\\s+", " "));
                    }
                }
                if (!out.isEmpty()) {
                    return out;
                }
            }
            Element parent = childElement(root, "parent");
            if (parent == null) {
                break;
            }
            String g = child(parent, "groupId");
            String a = child(parent, "artifactId");
            String v = child(parent, "version");
            pom = REPO.resolve(g.replace('.', '/')).resolve(a).resolve(v).resolve(a + "-" + v + ".pom");
        }
        return List.of();
    }

    static List<Component> mavenComponents(Path list) throws Exception {
        Pattern line = Pattern.compile("^\\s+([^:\\s]+):([^:]+):([^:]+):(?:([^:]+):)?([^:]+):(compile|runtime):(\\S+\\.jar)");
        List<Component> out = new ArrayList<>();
        for (String l : Files.readAllLines(list, StandardCharsets.UTF_8)) {
            Matcher m = line.matcher(l);
            if (!m.find()) {
                continue;
            }
            String group = m.group(1);
            String artifact = m.group(2);
            String version = m.group(5);
            Path jar = Path.of(m.group(7));
            Path pom = jar.resolveSibling(artifact + "-" + version + ".pom");
            out.add(new Component("maven", group + ":" + artifact, version, pomLicences(pom)));
        }
        return out;
    }

    /** Production (non-dev) packages of the frontend bundle, from package-lock.json. */
    static List<Component> npmComponents(Path frontend) throws IOException {
        JsonNode lock = JsonMapper.builder().build().readTree(frontend.resolve("package-lock.json").toFile());
        List<Component> out = new ArrayList<>();
        JsonNode packages = lock.get("packages");
        for (Iterator<Map.Entry<String, JsonNode>> it = packages.properties().iterator(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            String path = e.getKey();
            JsonNode p = e.getValue();
            if (path.isEmpty() || p.path("dev").asBoolean(false) || p.path("devOptional").asBoolean(false)) {
                continue;
            }
            String name = path.substring(path.lastIndexOf("node_modules/") + "node_modules/".length());
            String licence = p.path("license").asString("");
            if (licence.isBlank()) {
                Path pkg = frontend.resolve(path).resolve("package.json");
                if (Files.exists(pkg)) {
                    licence = JsonMapper.builder().build().readTree(pkg.toFile()).path("license").asString("");
                }
            }
            out.add(new Component("npm", name, p.path("version").asString(""), licence.isBlank() ? List.of() : List.of(licence)));
        }
        return out;
    }

    /** True when every licence option is GPL-family without a classpath exception (i.e. GPL cannot be avoided). */
    static boolean gplOnly(Component c) {
        if (c.licences().isEmpty()) {
            return false;
        }
        for (String l : c.licences()) {
            for (String option : l.split("(?i)\\s+OR\\s+|/|\\s+and/or\\s+")) {
                String o = option.toUpperCase(Locale.ROOT);
                boolean gplFamily = GPL.matcher(o).find() && !o.contains("LGPL") && !o.contains("LESSER");
                if (!gplFamily || CLASSPATH_EXCEPTION.matcher(option).find()) {
                    return false;
                }
            }
        }
        return true;
    }

    @Test
    @Tag("NFR-LIC-01")
    void writesTheThirdPartyReportAndFindsNoGplComponents() throws Exception {
        Path list = Path.of("target/runtime-dependencies.txt");
        assertThat(list).as("written by maven-dependency-plugin at generate-test-resources").exists();
        List<Component> all = new ArrayList<>(mavenComponents(list));
        assertThat(all).as("runtime Maven dependencies").hasSizeGreaterThan(100);
        Path frontend = Path.of("frontend");
        if (Files.exists(frontend.resolve("package-lock.json"))) {
            all.addAll(npmComponents(frontend));
        }
        all.sort((a, b) -> (a.ecosystem() + a.name()).compareTo(b.ecosystem() + b.name()));

        Map<String, Integer> byLicence = new TreeMap<>();
        Set<String> unknown = new LinkedHashSet<>();
        List<String> gpl = new ArrayList<>();
        StringBuilder csv = new StringBuilder("ecosystem,component,version,licence\n");
        StringBuilder md = new StringBuilder("""
                # Third-party licences

                Generated by the build (`LicenceReportTest`, NFR-LIC-01) from the runtime dependencies packaged in
                `ai-sep.jar`: Maven artifacts (licence from each POM or its parent POMs) and the production npm packages
                bundled in the web UI (licence from each package). Test-only and build-only tools are not shipped and
                not listed here (see `test-tools.md`). Where a component is offered under a choice of licences, AI-SEP
                uses it under the non-GPL option.

                | Ecosystem | Component | Version | Licence |
                | --- | --- | --- | --- |
                """);
        for (Component c : all) {
            byLicence.merge(c.licenceText(), 1, Integer::sum);
            if (c.licences().isEmpty()) {
                unknown.add(c.ecosystem() + " " + c.name() + " " + c.version());
            }
            if (gplOnly(c)) {
                gpl.add(c.name() + " " + c.version() + ": " + c.licenceText());
            }
            csv.append(c.ecosystem()).append(',').append(c.name()).append(',').append(c.version()).append(",\"")
                    .append(c.licenceText().replace("\"", "'")).append("\"\n");
            md.append("| ").append(c.ecosystem()).append(" | ").append(c.name()).append(" | ").append(c.version()).append(" | ")
                    .append(c.licenceText().replace("|", "/")).append(" |\n");
        }
        md.append("\n## Summary by licence\n\n| Licence | Components |\n| --- | --- |\n");
        byLicence.forEach((l, n) -> md.append("| ").append(l.replace("|", "/")).append(" | ").append(n).append(" |\n"));
        Path out = Path.of("target/licences");
        Files.createDirectories(out);
        Files.writeString(out.resolve("THIRD-PARTY-LICENSES.md"), md, StandardCharsets.UTF_8);
        Files.writeString(out.resolve("THIRD-PARTY-LICENSES.csv"), csv, StandardCharsets.UTF_8);

        assertThat(gpl).as("NFR-LIC-01: no GPL/AGPL component in the JAR").isEmpty();
        assertThat(unknown).as("every shipped component has a declared licence").isEmpty();
    }

    @Test
    void choicesAndExceptionsAreRecognised() {
        assertThat(gplOnly(new Component("maven", "x", "1", List.of("GNU General Public License, version 2")))).isTrue();
        assertThat(gplOnly(new Component("maven", "x", "1", List.of("GNU Affero General Public License v3")))).isTrue();
        assertThat(gplOnly(new Component("maven", "x", "1", List.of("EPL 2.0", "GPL2 w/ CPE")))).isFalse();
        assertThat(gplOnly(new Component("maven", "x", "1", List.of("GPL-2.0-with-classpath-exception")))).isFalse();
        assertThat(gplOnly(new Component("maven", "x", "1", List.of("GNU Lesser General Public License")))).isFalse();
        assertThat(gplOnly(new Component("npm", "x", "1", List.of("(MIT OR GPL-3.0)")))).isFalse();
        assertThat(gplOnly(new Component("npm", "x", "1", List.of("MIT")))).isFalse();
    }
}
