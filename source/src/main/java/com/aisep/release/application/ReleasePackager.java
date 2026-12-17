package com.aisep.release.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.documents.api.DocumentQuery;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.release.domain.ReleaseEvaluator;
import com.aisep.release.domain.ReleaseInputs;
import com.aisep.release.infrastructure.JdbcReleaseStore;
import com.aisep.release.infrastructure.JdbcReleaseStore.ArtifactRow;
import com.aisep.release.infrastructure.JdbcReleaseStore.ReleaseRow;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.scm.api.SourceArchive;
import com.aisep.securitytesting.api.SecurityAssessment;
import com.aisep.shared.Ids;
import com.aisep.testing.api.TestQuery;
import com.aisep.traceability.api.TraceQuery;

import tools.jackson.databind.json.JsonMapper;

/**
 * Prepares a release candidate (FR-RLS-004, -005; REL-14): the source archive of the release commit,
 * the release build's log and reports, the files of every required document, the test, security,
 * traceability, criteria and deployment-verification reports, and a manifest listing each artifact
 * with its SHA-256. Everything is kept write-once; the package is one ZIP of the artifacts and the
 * manifest, whose own hash binds the final release approval.
 */
@Component
class ReleasePackager implements JobHandler {

    static final String JOB_TYPE = "release.prepare";
    private static final Logger log = LoggerFactory.getLogger(ReleasePackager.class);

    private final JdbcReleaseStore store;
    private final ReleaseService releases;
    private final ReleaseInputsCollector collector;
    private final ProjectDirectory projects;
    private final SourceArchive sourceArchive;
    private final SandboxRuns runs;
    private final DocumentQuery documents;
    private final TestQuery tests;
    private final SecurityAssessment security;
    private final TraceQuery trace;
    private final BaselineQuery baselines;
    private final ArtifactStore artifacts;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Clock clock;

    ReleasePackager(JdbcReleaseStore store, ReleaseService releases, ReleaseInputsCollector collector, ProjectDirectory projects,
            SourceArchive sourceArchive, SandboxRuns runs, DocumentQuery documents, TestQuery tests, SecurityAssessment security,
            TraceQuery trace, BaselineQuery baselines, ArtifactStore artifacts, AuditRecorder audit, TransactionTemplate tx,
            JsonMapper json, Clock clock) {
        this.store = store;
        this.releases = releases;
        this.collector = collector;
        this.projects = projects;
        this.sourceArchive = sourceArchive;
        this.runs = runs;
        this.documents = documents;
        this.tests = tests;
        this.security = security;
        this.trace = trace;
        this.baselines = baselines;
        this.artifacts = artifacts;
        this.audit = audit;
        this.tx = tx;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public String type() {
        return JOB_TYPE;
    }

    @Override
    public @Nullable String operation() {
        return null;
    }

    @Override
    public JobOutcome handle(JobContext context) {
        UUID releaseId = UUID.fromString(json.readTree(context.payloadJson()).get("releaseId").asString());
        ReleaseRow r = store.release(releaseId).orElseThrow();
        if (!"PREPARING".equals(r.status())) {
            return JobOutcome.succeeded(json.writeValueAsString(Map.of("release", r.releaseKey(), "status", r.status())));
        }
        try {
            tx.executeWithoutResult(s -> build(r));
        } catch (RuntimeException e) {
            log.warn("Release {} could not be prepared: {}", r.releaseKey(), e.toString());
            tx.executeWithoutResult(s -> {
                store.failed(r.id(), "The release package could not be prepared: " + e.getMessage());
                audit.record(AuditEvent.bySystem("RELEASE_PREPARATION_FAILED", r.projectId(), Map.of("release", r.releaseKey(),
                        "reason", String.valueOf(e.getMessage())), AuditEvent.Outcome.FAILURE));
            });
            return JobOutcome.failed("RELEASE_NOT_PREPARED", String.valueOf(e.getMessage()));
        }
        releases.evaluate(r.projectId());
        ReleaseRow done = store.release(releaseId).orElseThrow();
        return JobOutcome.succeeded(json.writeValueAsString(Map.of("release", done.releaseKey(), "status", done.status())));
    }

    private record Entry(String kind, String name, ArtifactRow row) {}

    private void build(ReleaseRow r) {
        ProjectSummary p = projects.find(r.projectId()).orElseThrow();
        ReleaseInputs in = collector.collect(r.projectId());
        ReleaseEvaluator.Evaluation e = ReleaseEvaluator.evaluate(in);
        if (!e.preparable() || !r.commitSha().equals(e.commitSha())) {
            throw new IllegalStateException("The release criteria are no longer met at " + r.commitSha().substring(0, 12));
        }
        String base = "releases/" + r.projectId() + "/" + r.id() + "/" + Ids.newId() + "/";
        List<Entry> entries = new ArrayList<>();
        String sha12 = r.commitSha().substring(0, 12);

        // Source at the release commit.
        Path tmp = temp();
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                sourceArchive.archive(r.projectId(), r.commitSha(), p.key() + "-" + sha12, out);
            }
            entries.add(store(r, base, "SOURCE", "source/" + p.key() + "-" + sha12 + "-source.zip", tmp));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        } finally {
            delete(tmp);
        }

        // The release build: its log and reports.
        ReleaseEvaluator.Result build = e.result(ReleaseEvaluator.Criterion.REL_04);
        UUID buildRun = build.evidence().stream().filter(x -> "RUN".equals(x.type())).map(x -> UUID.fromString(x.id())).findFirst()
                .orElseThrow();
        for (SandboxRuns.Evidence ev : runs.evidence(buildRun)) {
            try (InputStream in2 = runs.openEvidence(buildRun, ev.name())) {
                entries.add(store(r, base, "BUILD", "build/" + ev.name(), in2, ev.sizeBytes()));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        // Required documents, every file of their current version.
        List<Map<String, Object>> documentList = new ArrayList<>();
        List<String> required = ReleaseEvaluator.requiredDocuments(in.targetScope());
        for (ReleaseInputs.Document d : in.documents()) {
            if (!required.contains(d.type())) {
                continue;
            }
            List<Map<String, Object>> files = new ArrayList<>();
            for (DocumentQuery.FileInfo f : documents.files(d.versionId())) {
                try (InputStream in2 = documents.open(d.versionId(), f.fileName())) {
                    Entry entry = store(r, base, "DOCUMENT", "documents/" + d.number() + "/" + f.fileName(), in2, f.sizeBytes());
                    entries.add(entry);
                    files.add(Map.of("name", entry.name(), "sha256", entry.row().sha256(), "size", entry.row().sizeBytes()));
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", d.type());
            m.put("number", d.number());
            m.put("version", d.version());
            m.put("versionId", d.versionId().toString());
            m.put("status", d.status());
            m.put("commit", d.commitSha());
            m.put("files", files);
            documentList.add(m);
        }

        // Reports.
        entries.add(storeBytes(r, base, "REPORT", "reports/test-results.json", json.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(tests.caseResults(r.projectId()))));
        entries.add(storeBytes(r, base, "REPORT", "reports/security-assessment.json", json.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(security.status(r.projectId()))));
        entries.add(storeBytes(r, base, "REPORT", "reports/requirements-traceability.csv", rtm(trace.matrix(r.projectId()))));
        entries.add(storeBytes(r, base, "REPORT", "reports/release-criteria.json", json.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(e.results())));
        ReleaseEvaluator.Result deploy = e.result(ReleaseEvaluator.Criterion.REL_13);
        UUID deployRun = deploy.evidence().stream().filter(x -> "RUN".equals(x.type())).map(x -> UUID.fromString(x.id()))
                .findFirst().orElseThrow();
        for (SandboxRuns.Evidence ev : runs.evidence(deployRun)) {
            if ("LOG".equals(ev.kind())) {
                try (InputStream in2 = runs.openEvidence(deployRun, ev.name())) {
                    entries.add(store(r, base, "REPORT", "reports/deployment-verification.log", in2, ev.sizeBytes()));
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
        }

        // Manifest.
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("release", r.releaseKey());
        manifest.put("label", r.versionLabel());
        manifest.put("project", Map.of("id", p.id().toString(), "key", p.key(), "name", p.name()));
        manifest.put("commit", r.commitSha());
        manifest.put("preparedAt", clock.instant().toString());
        baselines.approved(r.projectId()).ifPresent(b -> manifest.put("baseline", Map.of("number", b.baselineNo(), "contentHash",
                b.contentHash())));
        manifest.put("buildRun", buildRun.toString());
        manifest.put("deploymentVerificationRun", deployRun.toString());
        manifest.put("documents", documentList);
        manifest.put("criteria", e.results().stream().map(x -> Map.of("id", x.criterion().id(), "met", x.met(), "detail", x.detail()))
                .toList());
        manifest.put("artifacts", entries.stream().map(x -> Map.of("kind", x.kind(), "name", x.name(), "sha256", x.row().sha256(),
                "size", x.row().sizeBytes())).toList());
        byte[] manifestBytes = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest);
        Entry manifestEntry = storeBytes(r, base, "MANIFEST", "manifest.json", manifestBytes);

        // Package: the manifest and every artifact in one ZIP.
        Path pkg = temp();
        try {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(pkg))) {
                zip.putNextEntry(new ZipEntry("manifest.json"));
                zip.write(manifestBytes);
                zip.closeEntry();
                for (Entry x : entries) {
                    zip.putNextEntry(new ZipEntry(x.name()));
                    try (InputStream in2 = artifacts.open(x.row().storagePath())) {
                        in2.transferTo(zip);
                    }
                    zip.closeEntry();
                }
            }
            StoredArtifact stored;
            try (InputStream in2 = Files.newInputStream(pkg)) {
                stored = artifacts.store(base + r.releaseKey() + ".zip", in2, Files.size(pkg));
            }
            if (store.prepared(r.id(), json.writeValueAsString(manifest), manifestEntry.row().sha256(), stored.relativePath(),
                    stored.sha256(), stored.sizeBytes()) == 0) {
                throw new IllegalStateException("The release is no longer being prepared");
            }
            audit.record(AuditEvent.bySystem("RELEASE_CANDIDATE_RECORDED", r.projectId(), Map.of("release", r.releaseKey(),
                    "commit", r.commitSha(), "manifestSha256", manifestEntry.row().sha256(), "packageSha256", stored.sha256(),
                    "artifacts", entries.size()), AuditEvent.Outcome.SUCCESS));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        } finally {
            delete(pkg);
        }
    }

    private static byte[] rtm(TraceQuery.Matrix m) {
        StringBuilder sb = new StringBuilder("Requirement,Type,Design,Tasks,Commits,Test cases,Latest results,Defects,Findings\r\n");
        for (TraceQuery.MatrixRow r : m.rows()) {
            sb.append(String.join(",", List.of(r.requirement(), r.type(), String.join("; ", r.design()), String.join("; ", r.tasks()),
                    String.join("; ", r.commits()), String.join("; ", r.testCases()), String.join("; ", r.results()),
                    String.join("; ", r.defects()), String.join("; ", r.findings())).stream()
                    .map(c -> "\"" + (!c.isEmpty() && "=+-@".indexOf(c.charAt(0)) >= 0 ? "'" + c : c).replace("\"", "\"\"") + "\"")
                    .toList())).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private Entry store(ReleaseRow r, String base, String kind, String name, Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return store(r, base, kind, name, in, Files.size(file));
        }
    }

    private Entry storeBytes(ReleaseRow r, String base, String kind, String name, byte[] bytes) {
        return store(r, base, kind, name, new java.io.ByteArrayInputStream(bytes), bytes.length);
    }

    private Entry store(ReleaseRow r, String base, String kind, String name, InputStream in, long size) {
        StoredArtifact stored = artifacts.store(base + name, in, Math.max(size, 1));
        ArtifactRow row = new ArtifactRow(Ids.newId(), r.id(), kind, name, stored.relativePath(), stored.sha256(), stored.sizeBytes(),
                clock.instant());
        store.insertArtifact(row);
        return new Entry(kind, name, row);
    }

    private static Path temp() {
        try {
            return Files.createTempFile("aisep-release-", ".zip");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            // a temporary file left behind is removed by the operating system
        }
    }
}
