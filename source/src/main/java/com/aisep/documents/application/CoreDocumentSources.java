package com.aisep.documents.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.aisep.documents.domain.DocumentType;
import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.documents.spi.DocumentSource;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.traceability.api.TraceQuery;

/**
 * Datasets from modules the documents module already depends on: the project, its build and test
 * commands, its sandbox runs, the traceability matrix and the register of generated documents.
 * The matrix given to documents leaves out the documents column, so that generating a document does
 * not change the inputs of the documents that contain the matrix.
 */
@Component
class CoreDocumentSources implements DocumentSource {

    static final String OVERVIEW = "project.overview";
    static final String COMMANDS = "project.commands";
    static final String RUNS = "execution.runs";
    static final String MATRIX = "traceability.matrix";
    static final String COVERAGE = "traceability.coverage";
    static final String REGISTER = "documents.register";

    private final ProjectDirectory projects;
    private final SandboxRuns runs;
    private final TraceQuery trace;
    private final JdbcDocumentStore store;

    CoreDocumentSources(ProjectDirectory projects, SandboxRuns runs, TraceQuery trace, JdbcDocumentStore store) {
        this.projects = projects;
        this.runs = runs;
        this.trace = trace;
        this.store = store;
    }

    @Override
    public Set<String> datasets() {
        return Set.of(OVERVIEW, COMMANDS, RUNS, MATRIX, COVERAGE, REGISTER);
    }

    @Override
    public Optional<Dataset> dataset(UUID projectId, String name) {
        return switch (name) {
            case OVERVIEW -> projects.find(projectId).map(CoreDocumentSources::overview);
            case COMMANDS -> projects.commands(projectId).map(c -> {
                List<List<String>> rows = new ArrayList<>();
                c.build().forEach(cmd -> rows.add(List.of("Build", cmd)));
                c.test().forEach(cmd -> rows.add(List.of("Test", cmd)));
                return rows.isEmpty()
                        ? Dataset.unavailable(name, "Build and test commands", "No build or test commands are configured.")
                        : Dataset.table(name, "Build and test commands", List.of("Stage", "Command"), rows, List.of());
            });
            case RUNS -> Optional.of(runs(projectId));
            case MATRIX -> Optional.of(matrix(projectId));
            case COVERAGE -> Optional.of(coverage(projectId));
            case REGISTER -> Optional.of(register(projectId));
            default -> Optional.empty();
        };
    }

    /**
     * The project's identity and settings. The lifecycle state is left out: it moves with the
     * workflow — including READY_FOR_RELEASE and RELEASED themselves — and would mark every document
     * for review the moment the release it belongs to is recorded (D-184).
     */
    private static Dataset overview(ProjectSummary p) {
        return Dataset.table(OVERVIEW, "Project", List.of("Field", "Value"), List.of(
                List.of("Key", p.key()), List.of("Name", p.name()),
                List.of("Autonomy mode", p.autonomyMode().name()), List.of("Repository", p.repositoryMode().name()),
                List.of("Target scope", String.join(", ", p.targetScope().stream().map(Enum::name).sorted().toList()))),
                List.of());
    }

    private Dataset runs(UUID projectId) {
        List<List<String>> rows = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        for (SandboxRuns.RunInfo r : runs.recentRuns(projectId)) {
            if (!"BUILD".equals(r.kind()) && !"TEST".equals(r.kind())) {
                continue;
            }
            rows.add(List.of(r.id().toString(), r.kind(), r.purpose(), r.status(), r.outcome() == null ? "" : r.outcome(),
                    r.exitCode() == null ? "" : r.exitCode().toString(), r.commitSha() == null ? "" : r.commitSha(),
                    r.durationMs() == null ? "" : String.format(java.util.Locale.ROOT, "%.1f s", r.durationMs() / 1000.0),
                    r.finishedAt() == null ? "" : r.finishedAt().toString()));
            evidence.add("run:" + r.id());
        }
        return Dataset.table(RUNS, "Build and test runs", List.of("Run", "Kind", "Purpose", "Status", "Outcome", "Exit code",
                "Commit", "Duration", "Finished"), rows, evidence);
    }

    private Dataset matrix(UUID projectId) {
        TraceQuery.Matrix m = trace.matrix(projectId);
        if (m.rows().isEmpty()) {
            return Dataset.unavailable(MATRIX, "Requirements traceability matrix",
                    "There is no approved requirement baseline to trace.");
        }
        List<List<String>> rows = m.rows().stream().map(r -> List.of(r.requirement(), r.type(), r.text(),
                String.join("; ", r.design()), String.join("; ", r.tasks()), String.join("; ", r.commits()),
                String.join("; ", r.testCases()), String.join("; ", r.results()), String.join("; ", r.defects()),
                String.join("; ", r.findings()))).toList();
        return Dataset.table(MATRIX, "Requirements traceability matrix", List.of("Requirement", "Type", "Text", "Design",
                "Tasks", "Commits", "Test cases", "Latest results", "Defects", "Findings"), rows, List.of());
    }

    private Dataset coverage(UUID projectId) {
        TraceQuery.Coverage c = trace.matrix(projectId).coverage();
        if (c.requirements() == 0) {
            return Dataset.unavailable(COVERAGE, "Traceability coverage", "There is no approved requirement baseline to trace.");
        }
        return Dataset.table(COVERAGE, "Traceability coverage", List.of("Measure", "Requirements", "Share"), List.of(
                row("Baselined requirements", c.requirements(), c.requirements()),
                row("Traced to design (ADR or architecture)", c.withDesign(), c.requirements()),
                row("Traced to tasks", c.withTasks(), c.requirements()),
                row("Traced to commits", c.withCommits(), c.requirements()),
                row("Covered by test cases", c.withTests(), c.requirements()),
                row("All test cases passing", c.passing(), c.requirements())), List.of());
    }

    private static List<String> row(String label, int n, int of) {
        return List.of(label, String.valueOf(n), of == 0 ? "" : Math.round(100.0 * n / of) + "%");
    }

    private Dataset register(UUID projectId) {
        Map<UUID, JdbcDocumentStore.VersionRow> current = new java.util.HashMap<>();
        store.currentVersions(projectId).forEach(v -> current.put(v.documentId(), v));
        List<List<String>> rows = new ArrayList<>();
        for (JdbcDocumentStore.DocumentRow d : store.documents(projectId)) {
            // The status report lists the other documents; listing itself would make it stale on every regeneration.
            if (DocumentType.PROJECT_STATUS_REPORT.name().equals(d.documentType())) {
                continue;
            }
            JdbcDocumentStore.VersionRow v = current.get(d.id());
            rows.add(List.of(d.docNumber(), d.title(), String.valueOf(d.currentVersion()), v == null ? "" : v.status(),
                    v == null ? "" : String.valueOf(v.missingEvidence())));
        }
        return Dataset.table(REGISTER, "Generated documents", List.of("Number", "Title", "Version", "Status", "Evidence gaps"),
                rows, List.of());
    }
}
