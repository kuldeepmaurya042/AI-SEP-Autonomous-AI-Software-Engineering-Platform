package com.aisep.requirements.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.requirements.application.ArchitectureService.Basis;
import com.aisep.requirements.domain.ArchitectureArtifactType;
import com.aisep.requirements.domain.BasisClassification;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore;
import com.aisep.shared.AisepException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Architecture tools (SDD 6.4): the Architect submits artifacts, diagrams and ADRs and answers change
 * requests; every agent can read the architecture; a Developer can only ask for a change.
 */
@Component
class ArchitectureTools implements ToolProvider {

    private static final Set<ContentScope> REQ = Set.of(ContentScope.REQ_DOCS);

    private final ArchitectureService architecture;
    private final JsonMapper json;

    ArchitectureTools(ArchitectureService architecture, JsonMapper json) {
        this.architecture = architecture;
        this.json = json;
    }

    private static String types() {
        return Arrays.stream(ArchitectureArtifactType.values()).map(t -> "\"" + t.name() + "\"").collect(Collectors.joining(","));
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("read_architecture", "Reads the project's current architecture: design artifacts, diagrams, ADRs and change requests.",
                        """
                        {"type":"object","properties":{"part":{"type":"string","enum":["summary","artifact","diagrams","adrs","change_requests"]},
                          "artifactType":{"type":"string","enum":[%s]}},"required":["part"]}""".formatted(types()),
                        Operation.REQUIREMENT_READ, REQ),
                new Tool("submit_architecture", "Submits a new version of one design artifact with the statements it rests on.", """
                        {"type":"object","properties":{
                          "artifactType":{"type":"string","enum":[%s]},
                          "title":{"type":"string"},"content":{"type":"string","description":"Markdown"},
                          "basis":{"type":"array","items":{"type":"object","properties":{
                             "statement":{"type":"string"},
                             "classification":{"type":"string","enum":["CONFIRMED_REQUIREMENT","ASSUMPTION","CONSTRAINT","UNRESOLVED_DECISION"]},
                             "requirementKeys":{"type":"array","items":{"type":"string"}}},"required":["statement","classification"]}},
                          "changeNote":{"type":"string"}},
                         "required":["artifactType","title","content","basis"]}""".formatted(types()),
                        Operation.ARCHITECTURE_RUN, Set.of()),
                new Tool("submit_diagram", "Submits a diagram as PlantUML or Mermaid source (a new version of the same key replaces the old one).", """
                        {"type":"object","properties":{"key":{"type":"string","description":"e.g. system-context"},
                          "title":{"type":"string"},"format":{"type":"string","enum":["PLANTUML","MERMAID"]},
                          "source":{"type":"string"},"artifactType":{"type":"string","enum":[%s]}},
                         "required":["key","title","format","source"]}""".formatted(types()),
                        Operation.ARCHITECTURE_RUN, Set.of()),
                new Tool("submit_adr", "Records an architecture decision record; give an existing key to add a new version.", """
                        {"type":"object","properties":{"key":{"type":"string"},"title":{"type":"string"},
                          "status":{"type":"string","enum":["PROPOSED","ACCEPTED","SUPERSEDED","DEPRECATED","REJECTED"]},
                          "context":{"type":"string"},"decision":{"type":"string"},"alternatives":{"type":"string"},
                          "consequences":{"type":"string"},"supersedes":{"type":"string"},
                          "requirementKeys":{"type":"array","items":{"type":"string"}}},
                         "required":["title","status","context","decision","alternatives","consequences"]}""",
                        Operation.ARCHITECTURE_RUN, Set.of()),
                new Tool("propose_architecture_change", "Asks the Architect to change the approved architecture. Never change it yourself.", """
                        {"type":"object","properties":{"title":{"type":"string"},"description":{"type":"string",
                          "description":"What must change and why the current design does not work"},
                          "affected":{"type":"array","items":{"type":"string","enum":[%s]}}},"required":["title","description"]}""".formatted(types()),
                        Operation.DEVELOPER_RUN, Set.of()),
                new Tool("resolve_architecture_change", "Answers an architecture change request after assessing it.", """
                        {"type":"object","properties":{"key":{"type":"string"},"accepted":{"type":"boolean"},
                          "resolution":{"type":"string","description":"What was changed, or why the request is declined"}},
                         "required":["key","accepted","resolution"]}""",
                        Operation.ARCHITECTURE_RUN, Set.of()));
    }

    @Override
    public Result execute(Invocation call) {
        JsonNode in = json.readTree(call.inputJson());
        try {
            return switch (call.toolKey()) {
                case "read_architecture" -> read(call, in);
                case "submit_architecture" -> {
                    ArchitectureArtifactType type = type(in.path("artifactType").asString(""));
                    List<Basis> basis = new ArrayList<>();
                    for (JsonNode b : in.path("basis")) {
                        BasisClassification c;
                        try {
                            c = BasisClassification.valueOf(b.path("classification").asString("").toUpperCase(Locale.ROOT));
                        } catch (IllegalArgumentException e) {
                            c = null;
                        }
                        basis.add(new Basis(b.path("statement").asString(""), c, strings(b.path("requirementKeys"))));
                    }
                    int v = architecture.submitArtifact(call.userId(), call.projectId(), call.sessionId(), type,
                            in.path("title").asString(""), in.path("content").asString(""), basis, in.path("changeNote").asString(null));
                    yield Result.platform("Saved " + type.name() + " version " + v + ".");
                }
                case "submit_diagram" -> {
                    String at = in.path("artifactType").asString(null);
                    int v = architecture.submitDiagram(call.userId(), call.projectId(), call.sessionId(), in.path("key").asString(""),
                            in.path("title").asString(""), in.path("format").asString(""), in.path("source").asString(""),
                            at == null || at.isBlank() ? null : type(at));
                    yield Result.platform("Saved diagram " + in.path("key").asString("") + " version " + v
                            + ". It is rendered to PNG/SVG with document generation.");
                }
                case "submit_adr" -> {
                    String key = architecture.submitAdr(call.userId(), call.projectId(), call.sessionId(), in.path("key").asString(null),
                            in.path("title").asString(""), in.path("status").asString(""), in.path("context").asString(""),
                            in.path("decision").asString(""), in.path("alternatives").asString(""),
                            in.path("consequences").asString(""), in.path("supersedes").asString(null), strings(in.path("requirementKeys")));
                    yield Result.platform("Recorded " + key + ".");
                }
                case "propose_architecture_change" -> {
                    List<ArchitectureArtifactType> affected = new ArrayList<>();
                    for (String t : strings(in.path("affected"))) {
                        affected.add(type(t));
                    }
                    String key = architecture.proposeChange(call.userId(), call.projectId(), call.sessionId(),
                            in.path("title").asString(""), in.path("description").asString(""), affected);
                    yield Result.platform("Change request " + key + " sent to the Architect. Do not change the architecture; "
                            + "continue with work it does not affect.");
                }
                case "resolve_architecture_change" -> {
                    architecture.resolveChange(call.userId(), call.projectId(), in.path("key").asString(""),
                            in.path("accepted").asBoolean(false), in.path("resolution").asString(""));
                    yield Result.platform("Answered " + in.path("key").asString("") + ".");
                }
                default -> Result.error("Unknown tool " + call.toolKey());
            };
        } catch (AisepException e) {
            return Result.error("Not saved: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error("Not saved: " + e.getMessage());
        }
    }

    private static ArchitectureArtifactType type(String name) {
        try {
            return ArchitectureArtifactType.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("\"" + name + "\" is not a design artifact type.");
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(v -> out.add(v.asString("")));
        return out;
    }

    private Result read(Invocation call, JsonNode in) {
        StringBuilder sb = new StringBuilder();
        switch (in.path("part").asString("summary")) {
            case "artifact" -> {
                ArchitectureArtifactType type = type(in.path("artifactType").asString(""));
                var v = architecture.versions(call.projectId(), type).stream().findFirst();
                if (v.isEmpty()) {
                    return Result.platform(type.name() + " has not been written yet.");
                }
                sb.append("# ").append(v.get().title()).append(" (").append(type.name()).append(" v").append(v.get().versionNo())
                        .append(")\n\n").append(v.get().content()).append("\n\nBasis: ").append(v.get().basisJson()).append('\n');
            }
            case "diagrams" -> architecture.diagrams(call.projectId()).forEach(d -> sb.append("## ").append(d.diagramKey())
                    .append(" v").append(d.versionNo()).append(" (").append(d.format()).append("): ").append(d.title())
                    .append("\n").append(d.source()).append("\n\n"));
            case "adrs" -> architecture.adrs(call.projectId()).forEach(a -> sb.append("## ").append(a.adrKey()).append(" v")
                    .append(a.versionNo()).append(" [").append(a.status()).append("] ").append(a.title()).append("\nContext: ")
                    .append(a.context()).append("\nDecision: ").append(a.decision()).append("\nAlternatives: ")
                    .append(a.alternatives()).append("\nConsequences: ").append(a.consequences()).append("\n\n"));
            case "change_requests" -> architecture.changeRequests(call.projectId()).forEach(c -> sb.append(c.acrKey()).append(" [")
                    .append(c.status()).append("] ").append(c.title()).append(": ").append(c.description())
                    .append(c.resolution() == null ? "" : "\nResolution: " + c.resolution()).append("\n\n"));
            default -> {
                List<JdbcArchitectureStore.ArtifactVersion> arts = architecture.artifacts(call.projectId());
                sb.append("Design artifacts (").append(arts.size()).append(" of ").append(ArchitectureArtifactType.values().length)
                        .append("):\n");
                for (ArchitectureArtifactType t : ArchitectureArtifactType.values()) {
                    var a = arts.stream().filter(x -> x.artifactType().equals(t.name())).findFirst();
                    sb.append("- ").append(t.name()).append(": ").append(a.map(x -> "v" + x.versionNo() + " " + x.title()).orElse("missing"))
                            .append('\n');
                }
                sb.append("Diagrams: ").append(architecture.diagrams(call.projectId()).size()).append("; ADRs: ")
                        .append(architecture.adrs(call.projectId()).size()).append("; open change requests: ")
                        .append(architecture.openChangeRequests(call.projectId())).append('\n');
            }
        }
        return Result.data(sb.length() == 0 ? "Nothing recorded yet.\n" : sb.toString(), "architecture",
                in.path("part").asString("summary"), REQ);
    }
}
