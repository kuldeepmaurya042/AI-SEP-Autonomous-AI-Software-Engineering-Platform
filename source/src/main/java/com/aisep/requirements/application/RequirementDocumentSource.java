package com.aisep.requirements.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.documents.spi.DocumentSource;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.requirements.domain.ArchitectureArtifactType;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import com.aisep.traceability.spi.TraceSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Requirements and architecture records for generated documents and trace links: the approved
 * baseline and its requirements by type, the registers, change requests, every architecture
 * artifact with its basis and diagrams, and the ADRs.
 */
@Component
class RequirementDocumentSource implements DocumentSource, TraceSource {

    private static final Map<String, String> TYPES = Map.of(
            "requirements.functional", "FUNCTIONAL", "requirements.nonfunctional", "NON_FUNCTIONAL",
            "requirements.interfaces", "INTERFACE", "requirements.data", "DATA", "requirements.constraints", "CONSTRAINT");
    private static final Map<String, String> REGISTERS = Map.of(
            "registers.assumptions", "ASSUMPTION", "registers.constraints", "CONSTRAINT", "registers.risks", "RISK",
            "registers.open_issues", "OPEN_ISSUE");
    private static final List<String> REQUIREMENT_COLUMNS = List.of("Key", "Type", "Priority", "Requirement",
            "Acceptance criteria");

    private final BaselineQuery baselines;
    private final BaselineService baselineService;
    private final JdbcRequirementStore requirements;
    private final JdbcArchitectureStore architecture;
    private final JsonMapper json;

    RequirementDocumentSource(BaselineQuery baselines, BaselineService baselineService, JdbcRequirementStore requirements,
            JdbcArchitectureStore architecture, JsonMapper json) {
        this.baselines = baselines;
        this.baselineService = baselineService;
        this.requirements = requirements;
        this.architecture = architecture;
        this.json = json;
    }

    static String artifactDataset(ArchitectureArtifactType t) {
        return "architecture." + t.name().toLowerCase(Locale.ROOT);
    }

    @Override
    public Set<String> datasets() {
        Set<String> out = new LinkedHashSet<>(List.of("requirements.summary", "requirements.baseline",
                "requirements.change_requests", "architecture.adrs", "architecture.change_requests"));
        out.addAll(TYPES.keySet());
        out.addAll(REGISTERS.keySet());
        for (ArchitectureArtifactType t : ArchitectureArtifactType.values()) {
            out.add(artifactDataset(t));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Dataset> dataset(UUID projectId, String name) {
        if (TYPES.containsKey(name)) {
            return Optional.of(byType(projectId, name, TYPES.get(name)));
        }
        if (REGISTERS.containsKey(name)) {
            return Optional.of(register(projectId, name, REGISTERS.get(name)));
        }
        if (name.startsWith("architecture.") && !name.equals("architecture.adrs") && !name.equals("architecture.change_requests")) {
            for (ArchitectureArtifactType t : ArchitectureArtifactType.values()) {
                if (artifactDataset(t).equals(name)) {
                    return Optional.of(artifact(projectId, name, t));
                }
            }
            return Optional.empty();
        }
        return switch (name) {
            case "requirements.summary" -> Optional.of(summary(projectId));
            case "requirements.baseline" -> Optional.of(baseline(projectId));
            case "requirements.change_requests" -> Optional.of(changeRequests(projectId));
            case "architecture.adrs" -> Optional.of(adrs(projectId));
            case "architecture.change_requests" -> Optional.of(architectureChanges(projectId));
            default -> Optional.empty();
        };
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> context(UUID projectId) {
        return baselines.approved(projectId).map(b -> Map.of("baselineNo", String.valueOf(b.baselineNo()), "baselineHash",
                b.contentHash())).orElse(Map.of());
    }

    private static final String NO_BASELINE = "There is no approved requirement baseline.";

    private Dataset summary(UUID projectId) {
        var row = baselineService.approved(projectId);
        var b = baselines.approved(projectId);
        if (row.isEmpty() || b.isEmpty()) {
            return Dataset.unavailable("requirements.summary", "Requirement baseline", NO_BASELINE);
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        b.get().requirements().forEach(r -> counts.merge(r.type(), 1, Integer::sum));
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("Baseline", String.valueOf(b.get().baselineNo())));
        rows.add(List.of("Requirements", String.valueOf(b.get().requirements().size())));
        counts.forEach((t, n) -> rows.add(List.of(label(t), String.valueOf(n))));
        return Dataset.of("requirements.summary", "Requirement baseline " + b.get().baselineNo(), List.of("Item", "Value"),
                rows, row.get().summary(), List.of(), List.of("baseline:" + b.get().baselineNo())).withVersion(b.get().contentHash());
    }

    private static String label(String type) {
        return switch (type) {
            case "FUNCTIONAL" -> "Functional";
            case "NON_FUNCTIONAL" -> "Non-functional";
            case "INTERFACE" -> "Interface";
            case "DATA" -> "Data";
            case "CONSTRAINT" -> "Constraint";
            default -> type;
        };
    }

    private Dataset baseline(UUID projectId) {
        var b = baselines.approved(projectId);
        if (b.isEmpty()) {
            return Dataset.unavailable("requirements.baseline", "Baselined requirements", NO_BASELINE);
        }
        List<List<String>> rows = b.get().requirements().stream().map(r -> List.of(r.key(), label(r.type()), r.priority(),
                r.text(), r.acceptanceCriteria())).toList();
        return Dataset.table("requirements.baseline", "Baselined requirements (baseline " + b.get().baselineNo() + ")",
                REQUIREMENT_COLUMNS, rows, List.of("baseline:" + b.get().baselineNo())).withVersion(b.get().contentHash());
    }

    private Dataset byType(UUID projectId, String name, String type) {
        var b = baselines.approved(projectId);
        String title = label(type) + " requirements";
        if (b.isEmpty()) {
            return Dataset.unavailable(name, title, NO_BASELINE);
        }
        List<List<String>> rows = b.get().requirements().stream().filter(r -> type.equals(r.type()))
                .map(r -> List.of(r.key(), label(r.type()), r.priority(), r.text(), r.acceptanceCriteria())).toList();
        return Dataset.table(name, title, REQUIREMENT_COLUMNS, rows, List.of("baseline:" + b.get().baselineNo()));
    }

    private Dataset register(UUID projectId, String name, String register) {
        String title = switch (register) {
            case "ASSUMPTION" -> "Assumptions";
            case "CONSTRAINT" -> "Constraints register";
            case "RISK" -> "Risks";
            default -> "Open issues";
        };
        List<List<String>> rows = new ArrayList<>();
        for (var r : requirements.registers(projectId, register)) {
            rows.add(List.of(r.entryKey(), r.text(), attributes(r.attributesJson()), r.source()));
        }
        return Dataset.table(name, title, List.of("Key", "Entry", "Attributes", "Source"), rows, List.of());
    }

    private String attributes(String attributesJson) {
        JsonNode n = json.readTree(attributesJson);
        List<String> out = new ArrayList<>();
        for (var e : n.properties()) {
            JsonNode v = e.getValue();
            String value = v.isArray() ? String.join(", ", java.util.stream.StreamSupport.stream(v.spliterator(), false)
                    .map(x -> x.asString("")).toList()) : v.isValueNode() ? v.asString("") : v.toString();
            out.add(e.getKey() + ": " + value);
        }
        return String.join("; ", out);
    }

    private Dataset changeRequests(UUID projectId) {
        List<List<String>> rows = new ArrayList<>();
        for (var c : requirements.changeRequests(projectId)) {
            rows.add(List.of(c.crKey(), c.title(), c.status(), String.valueOf(c.baselineFrom()),
                    c.baselineTo() == null ? "" : String.valueOf(c.baselineTo()), c.createdAt().toString().substring(0, 10),
                    c.decidedAt() == null ? "" : c.decidedAt().toString().substring(0, 10)));
        }
        return Dataset.table("requirements.change_requests", "Requirement change requests", List.of("Key", "Title", "Status",
                "From baseline", "To baseline", "Raised", "Decided"), rows, List.of());
    }

    private Dataset artifact(UUID projectId, String name, ArchitectureArtifactType type) {
        var current = architecture.currentArtifacts(projectId).stream().filter(a -> type.name().equals(a.artifactType()))
                .findFirst();
        if (current.isEmpty()) {
            return Dataset.unavailable(name, type.label(), "The Architect has not delivered the " + type.label().toLowerCase(
                    Locale.ROOT) + " yet.");
        }
        var a = current.get();
        List<List<String>> basis = new ArrayList<>();
        for (JsonNode b : json.readTree(a.basisJson())) {
            List<String> keys = new ArrayList<>();
            b.path("requirementKeys").forEach(k -> keys.add(k.asString("")));
            basis.add(List.of(b.path("statement").asString(""), b.path("classification").asString(""), String.join(", ", keys)));
        }
        List<Diagram> diagrams = architecture.currentDiagrams(projectId).stream()
                .filter(d -> type.name().equals(d.artifactType()))
                .map(d -> new Diagram(d.diagramKey(), d.title(), d.format(), d.source())).toList();
        return Dataset.of(name, a.title() + " (version " + a.versionNo() + ")", List.of("Statement", "Basis", "Requirements"),
                basis, a.content(), diagrams, List.of("architecture:" + type.name() + ":v" + a.versionNo()));
    }

    private Dataset adrs(UUID projectId) {
        var adrs = architecture.currentAdrs(projectId);
        if (adrs.isEmpty()) {
            return Dataset.unavailable("architecture.adrs", "Architecture decision records",
                    "No architecture decision has been recorded.");
        }
        List<List<String>> rows = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        List<String> evidence = new ArrayList<>();
        for (var a : adrs) {
            List<String> keys = keys(a.requirementKeysJson());
            rows.add(List.of(a.adrKey(), a.title(), a.status(), String.join(", ", keys), a.supersedes() == null ? "" : a.supersedes()));
            text.append("# ").append(a.adrKey()).append(": ").append(a.title()).append(" (").append(a.status()).append(")\n\n")
                    .append("## Context\n\n").append(a.context()).append("\n\n## Decision\n\n").append(a.decision())
                    .append("\n\n## Alternatives\n\n").append(a.alternatives()).append("\n\n## Consequences\n\n")
                    .append(a.consequences()).append("\n\n");
            evidence.add(a.adrKey());
        }
        return Dataset.of("architecture.adrs", "Architecture decision records", List.of("ADR", "Title", "Status", "Requirements",
                "Supersedes"), rows, text.toString().strip(), List.of(), evidence);
    }

    private List<String> keys(String jsonArray) {
        List<String> out = new ArrayList<>();
        json.readTree(jsonArray).forEach(k -> out.add(k.asString("")));
        return out;
    }

    private Dataset architectureChanges(UUID projectId) {
        List<List<String>> rows = new ArrayList<>();
        for (var c : architecture.changeRequests(projectId)) {
            rows.add(List.of(c.acrKey(), c.title(), c.status(), c.resolution() == null ? "" : c.resolution(),
                    c.createdAt().toString().substring(0, 10)));
        }
        return Dataset.table("architecture.change_requests", "Architecture change requests", List.of("Key", "Title", "Status",
                "Resolution", "Raised"), rows, List.of());
    }

    // --- trace links

    @Override
    @Transactional(readOnly = true)
    public List<Link> links(UUID projectId) {
        List<Link> out = new ArrayList<>();
        var b = baselines.approved(projectId);
        b.ifPresent(base -> base.requirements().forEach(r -> out.add(new Link("REQUIREMENT", r.key(), "BASELINE",
                String.valueOf(base.baselineNo()), "IN_BASELINE", ""))));
        for (var a : architecture.currentAdrs(projectId)) {
            for (String k : keys(a.requirementKeysJson())) {
                out.add(new Link("ADR", a.adrKey(), "REQUIREMENT", k, "ADDRESSES", a.title()));
            }
        }
        for (var a : architecture.currentArtifacts(projectId)) {
            Set<String> cited = new LinkedHashSet<>();
            for (JsonNode basis : json.readTree(a.basisJson())) {
                basis.path("requirementKeys").forEach(k -> cited.add(k.asString("")));
            }
            for (String k : cited) {
                out.add(new Link("ARCHITECTURE", a.artifactType(), "REQUIREMENT", k, "DESIGNS", a.title()));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Node> nodes(UUID projectId) {
        List<Node> out = new ArrayList<>();
        baselines.approved(projectId).ifPresent(base -> base.requirements().forEach(r -> out.add(new Node("REQUIREMENT", r.key(),
                r.text().length() > 200 ? r.text().substring(0, 200) + "…" : r.text(), label(r.type())))));
        for (var a : architecture.currentAdrs(projectId)) {
            out.add(new Node("ADR", a.adrKey(), a.title(), a.status()));
        }
        for (var a : architecture.currentArtifacts(projectId)) {
            out.add(new Node("ARCHITECTURE", a.artifactType(), a.title(), "v" + a.versionNo()));
        }
        return out;
    }
}
