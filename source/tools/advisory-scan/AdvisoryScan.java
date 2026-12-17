import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.apache.maven.artifact.versioning.ComparableVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Matches the Maven components of a CycloneDX SBOM against the GitHub Advisory Database (reviewed
 * advisories, OSV format), using Maven's own version ordering. A supplementary dependency scan for
 * SEC-50 while the NVD and Trivy databases are unreachable from the build workspace (D-236); it does
 * not replace Dependency-Check or Trivy.
 *
 * <p>Usage: java -cp maven-artifact.jar:jackson-databind.jar:jackson-core.jar:jackson-annotations.jar
 * AdvisoryScan.java SBOM.json ADVISORY_DIR REPORT.md
 *
 * <p>Exit code 0 when no Critical or High advisory affects a component, 2 otherwise.
 */
public class AdvisoryScan {

    record Component(String group, String artifact, String version) {
        String name() {
            return group + ":" + artifact;
        }
    }

    record Hit(Component component, String id, String severity, String summary, String fixed, List<String> aliases) {}

    public static void main(String[] args) throws IOException {
        JsonMapper json = JsonMapper.builder().build();
        Map<String, List<Component>> byName = new HashMap<>();
        int components = 0;
        for (JsonNode c : json.readTree(Files.readString(Path.of(args[0]))).path("components")) {
            String purl = c.path("purl").asString("");
            if (!purl.startsWith("pkg:maven/")) {
                continue;
            }
            String[] gav = purl.substring("pkg:maven/".length()).split("\\?")[0].split("@");
            String[] ga = gav[0].split("/");
            Component comp = new Component(ga[0], ga[1], gav[1]);
            byName.computeIfAbsent(comp.name(), k -> new ArrayList<>()).add(comp);
            components++;
        }
        List<Hit> hits = new ArrayList<>();
        int advisories = 0;
        try (Stream<Path> files = Files.walk(Path.of(args[1]))) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".json"))::iterator) {
                JsonNode a = json.readTree(Files.readString(file));
                if (!a.path("withdrawn").isMissingNode() && !a.path("withdrawn").isNull()) {
                    continue;
                }
                advisories++;
                for (JsonNode affected : a.path("affected")) {
                    JsonNode pkg = affected.path("package");
                    if (!"Maven".equals(pkg.path("ecosystem").asString(""))) {
                        continue;
                    }
                    List<Component> candidates = byName.get(pkg.path("name").asString(""));
                    if (candidates == null) {
                        continue;
                    }
                    for (Component comp : candidates) {
                        String fixed = affects(affected, comp.version());
                        if (fixed != null) {
                            List<String> aliases = new ArrayList<>();
                            a.path("aliases").forEach(x -> aliases.add(x.asString("")));
                            hits.add(new Hit(comp, a.path("id").asString(""),
                                    a.path("database_specific").path("severity").asString("UNKNOWN"),
                                    a.path("summary").asString(""), fixed, aliases));
                        }
                    }
                }
            }
        }
        Map<String, Integer> counts = new TreeMap<>();
        hits.forEach(h -> counts.merge(h.severity(), 1, Integer::sum));
        StringBuilder out = new StringBuilder("# Advisory scan of the AI-SEP SBOM\n\n");
        out.append("- Components (Maven): ").append(components).append('\n');
        out.append("- Advisories read (GitHub-reviewed, not withdrawn): ").append(advisories).append('\n');
        out.append("- Matches by severity: ").append(counts.isEmpty() ? "none" : counts).append("\n\n");
        if (!hits.isEmpty()) {
            out.append("| Severity | Component | Version | Advisory | Aliases | Fixed in | Summary |\n");
            out.append("| --- | --- | --- | --- | --- | --- | --- |\n");
            hits.stream().sorted((x, y) -> rank(y.severity()) - rank(x.severity())).forEach(h -> out.append("| ")
                    .append(h.severity()).append(" | ").append(h.component().name()).append(" | ").append(h.component().version())
                    .append(" | ").append(h.id()).append(" | ").append(String.join(", ", h.aliases())).append(" | ")
                    .append(h.fixed()).append(" | ").append(h.summary().replace("|", "/")).append(" |\n"));
        }
        Files.writeString(Path.of(args[2]), out);
        System.out.print(out);
        boolean blocking = hits.stream().anyMatch(h -> rank(h.severity()) >= rank("HIGH"));
        System.exit(blocking ? 2 : 0);
    }

    private static int rank(String severity) {
        return switch (severity) {
            case "CRITICAL" -> 4;
            case "HIGH" -> 3;
            case "MODERATE" -> 2;
            case "LOW" -> 1;
            default -> 0;
        };
    }

    /** The first fixed version when {@code version} is affected (or "none"), null when it is not. */
    static String affects(JsonNode affected, String version) {
        ComparableVersion v = new ComparableVersion(version);
        for (JsonNode listed : affected.path("versions")) {
            if (new ComparableVersion(listed.asString("")).equals(v)) {
                return fixedOf(affected);
            }
        }
        for (JsonNode range : affected.path("ranges")) {
            if (!"ECOSYSTEM".equals(range.path("type").asString(""))) {
                continue;
            }
            ComparableVersion introduced = null;
            for (JsonNode event : range.path("events")) {
                if (event.has("introduced")) {
                    String i = event.path("introduced").asString("0");
                    introduced = new ComparableVersion("0".equals(i) ? "0" : i);
                } else if (introduced != null && event.has("fixed")) {
                    if (v.compareTo(introduced) >= 0 && v.compareTo(new ComparableVersion(event.path("fixed").asString())) < 0) {
                        return event.path("fixed").asString();
                    }
                    introduced = null;
                } else if (introduced != null && event.has("last_affected")) {
                    if (v.compareTo(introduced) >= 0
                            && v.compareTo(new ComparableVersion(event.path("last_affected").asString())) <= 0) {
                        return "none";
                    }
                    introduced = null;
                }
            }
            if (introduced != null && v.compareTo(introduced) >= 0) {
                return "none";
            }
        }
        return null;
    }

    private static String fixedOf(JsonNode affected) {
        for (JsonNode range : affected.path("ranges")) {
            for (JsonNode event : range.path("events")) {
                if (event.has("fixed")) {
                    return event.path("fixed").asString();
                }
            }
        }
        return "none";
    }
}
