package com.aisep.documents.application;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.aisep.documents.domain.DocumentAssembler;
import com.aisep.documents.domain.DocumentFormat;
import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.domain.DocumentType;
import com.aisep.documents.infrastructure.DocxRenderer;
import com.aisep.documents.infrastructure.DrawioWriter;
import com.aisep.documents.infrastructure.ImageChecks;
import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.documents.infrastructure.JdbcDocumentStore.DocumentRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.FileRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.ProseRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.VersionRow;
import com.aisep.documents.infrastructure.SheetRenderer;
import com.aisep.documents.infrastructure.SlideRenderer;
import com.aisep.documents.infrastructure.TemplateTextRenderer;
import com.aisep.documents.spi.DocumentSource.Dataset;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.api.WorkspaceInput;
import com.aisep.execution.spi.RunInputs;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.jobs.spi.StepState;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.shared.Ids;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The generation job (SDD 10.2): assemble the model from records, render the in-process formats,
 * render diagrams to PNG and SVG in the render sandbox, render DOCX and PPTX with those images,
 * convert the DOCX to PDF in the render sandbox, then set the status: FAILED when a defined format
 * could not be produced, INCOMPLETE while evidence is missing, otherwise COMPLETE (FR-DGN-009).
 * While a render run works the job waits in PAUSED_CHILD without holding a worker. Render runs get
 * only the files this job prepared, never the project source, and have no network.
 */
@Component
class DocumentGenerator implements JobHandler, RunInputs {

    static final String JOB_TYPE = "documents.generate";
    static final String PHASE_DIAGRAMS = "DIAGRAMS";
    static final String PHASE_PDF = "PDF";
    private static final Logger log = LoggerFactory.getLogger(DocumentGenerator.class);

    private final JdbcDocumentStore store;
    private final DocumentSources sources;
    private final TemplateService templates;
    private final DocxRenderer docx;
    private final TemplateTextRenderer text;
    private final SheetRenderer sheets;
    private final SlideRenderer slides;
    private final DrawioWriter drawio;
    private final SandboxRuns runs;
    private final ArtifactStore artifacts;
    private final DocumentProperties properties;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Clock clock;

    DocumentGenerator(JdbcDocumentStore store, DocumentSources sources, TemplateService templates, DocxRenderer docx,
            TemplateTextRenderer text, SheetRenderer sheets, SlideRenderer slides, DrawioWriter drawio, SandboxRuns runs,
            ArtifactStore artifacts, DocumentProperties properties, TransactionTemplate tx, JsonMapper json, Clock clock) {
        this.store = store;
        this.sources = sources;
        this.templates = templates;
        this.docx = docx;
        this.text = text;
        this.sheets = sheets;
        this.slides = slides;
        this.drawio = drawio;
        this.runs = runs;
        this.artifacts = artifacts;
        this.properties = properties;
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
        return "DOCUMENT_GENERATE";
    }

    @Override
    public JobOutcome handle(JobContext context) {
        UUID versionId = UUID.fromString(json.readTree(context.payloadJson()).get("versionId").asString());
        VersionRow v = store.version(versionId).orElseThrow(() -> new IllegalStateException("Version " + versionId + " is missing"));
        if (!"RENDERING".equals(v.status())) {
            return JobOutcome.succeeded(result(v));
        }
        DocumentRow doc = store.document(v.documentId()).orElseThrow();
        DocumentType type = DocumentType.valueOf(doc.documentType());
        if (context.step("assemble").status() != StepState.Status.COMPLETED) {
            tx.executeWithoutResult(s -> assemble(doc, type, store.version(versionId).orElseThrow()));
            context.stepCompleted("assemble", null);
        }
        if (!context.checkAccess()) {
            return JobOutcome.cancelledForPermission("The requester may no longer generate documents");
        }
        v = store.version(versionId).orElseThrow();
        DocumentModel model = json.readValue(v.modelJson(), DocumentModel.class);
        if (!model.figures().isEmpty() && context.step("diagrams").status() != StepState.Status.COMPLETED) {
            Optional<JobOutcome> wait = phase(context, v, "diagrams", PHASE_DIAGRAMS, diagramCommands(model));
            if (wait.isPresent()) {
                return wait.get();
            }
            ingestDiagrams(store.version(versionId).orElseThrow(), model);
            context.stepCompleted("diagrams", null);
        }
        if (context.step("office").status() != StepState.Status.COMPLETED) {
            renderOffice(store.version(versionId).orElseThrow(), doc, type, model);
            context.stepCompleted("office", null);
        }
        if (context.step("pdf").status() != StepState.Status.COMPLETED) {
            Optional<JobOutcome> wait = phase(context, store.version(versionId).orElseThrow(), "pdf", PHASE_PDF, pdfCommands());
            if (wait.isPresent()) {
                return wait.get();
            }
            ingestPdf(store.version(versionId).orElseThrow(), doc);
            context.stepCompleted("pdf", null);
        }
        return JobOutcome.succeeded(result(finish(store.version(versionId).orElseThrow(), model)));
    }

    private String result(VersionRow v) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("versionId", v.id().toString());
        r.put("version", v.versionNo());
        r.put("status", v.status());
        r.put("missingEvidence", v.missingEvidence());
        r.put("files", store.files(v.id()).size());
        r.put("detail", v.renderDetail());
        return json.writeValueAsString(r);
    }

    // --- step 1: assemble and render what needs no sandbox

    private void assemble(DocumentRow doc, DocumentType type, VersionRow v) {
        UUID projectId = doc.projectId();
        Map<String, Dataset> datasets = new LinkedHashMap<>();
        for (String name : type.datasets()) {
            datasets.put(name, sources.dataset(projectId, name));
        }
        Map<String, String> context = sources.context(projectId);
        Map<String, DocumentAssembler.SectionProse> prose = new HashMap<>();
        for (ProseRow p : store.latestProse(projectId, type.name())) {
            List<String> named = new ArrayList<>();
            json.readTree(p.sourcesJson()).forEach(n -> named.add(n.asString()));
            String author = p.agentSessionId() == null ? "a project member" : "the Documentation agent";
            prose.put(p.sectionKey(), new DocumentAssembler.SectionProse(p.text(), named, author,
                    p.createdAt().atOffset(ZoneOffset.UTC).toLocalDate().toString()));
        }
        List<DocumentModel.Revision> revisions = new ArrayList<>();
        for (VersionRow old : store.versions(doc.id())) {
            if (old.versionNo() < v.versionNo()) {
                revisions.add(new DocumentModel.Revision(old.versionNo(), date(old.createdAt()), old.status(), old.changeNote()));
            }
        }
        // The status the files carry is decided by the evidence (rendering failures are reported by the platform).
        DocumentModel draft = DocumentAssembler.assemble(type, metadata(doc, type, v, context, "RENDERING"), revisions, datasets,
                prose);
        String status = draft.missingEvidence() > 0 ? "INCOMPLETE" : "COMPLETE";
        revisions.add(new DocumentModel.Revision(v.versionNo(), date(v.createdAt()), status, v.changeNote()));
        DocumentModel model = DocumentAssembler.assemble(type, metadata(doc, type, v, context, status), revisions, datasets, prose);
        ObjectNode inputs = json.createObjectNode();
        ObjectNode ds = inputs.putObject("datasets");
        datasets.forEach((name, d) -> ds.put(name, d.version()));
        ObjectNode ctx = inputs.putObject("context");
        context.forEach(ctx::put);
        List<String> adrs = model.evidence().stream().filter(e -> e.startsWith("ADR-")).toList();
        List<String> evidence = model.evidence().stream().filter(e -> !e.startsWith("ADR-")).toList();
        List<DocumentFormat> formats = type.formats(!model.figures().isEmpty());
        String modelJson = json.writeValueAsString(model);
        store.assembled(v.id(), modelJson, json.writeValueAsString(inputs), integer(context.get("baselineNo")),
                context.get("commitSha"), json.writeValueAsString(evidence), json.writeValueAsString(adrs), model.missingEvidence(),
                sha256Hex(modelJson), json.writeValueAsString(formats.stream().map(Enum::name).toList()));
        String base = baseName(doc, v);
        for (DocumentFormat f : List.of(DocumentFormat.MARKDOWN, DocumentFormat.HTML, DocumentFormat.TEXT)) {
            String template = new String(templates.active(type, f), StandardCharsets.UTF_8);
            save(v, f, base + "." + f.extension(), text.render(f, template, model).getBytes(StandardCharsets.UTF_8));
        }
        save(v, DocumentFormat.XLSX, base + ".xlsx", sheets.xlsx(model));
        if (type.primaryDataset() != null) {
            Dataset primary = datasets.get(type.primaryDataset());
            List<String> columns = primary != null && primary.available() && !primary.columns().isEmpty() ? primary.columns()
                    : List.of("Evidence not available");
            List<List<String>> rows = primary != null && primary.available() ? primary.rows()
                    : List.of(List.of(primary == null || primary.unavailableReason() == null ? "" : primary.unavailableReason()));
            save(v, DocumentFormat.CSV, base + ".csv", sheets.csv(columns, rows));
        }
        for (DocumentModel.Figure fig : model.figures()) {
            DocumentFormat source = "MERMAID".equals(fig.format()) ? DocumentFormat.MERMAID : DocumentFormat.PLANTUML;
            save(v, source, fig.fileBase() + "." + source.extension(), fig.source().getBytes(StandardCharsets.UTF_8));
        }
    }

    private DocumentModel.Metadata metadata(DocumentRow doc, DocumentType type, VersionRow v, Map<String, String> context,
            String status) {
        Dataset overview = sources.dataset(doc.projectId(), CoreDocumentSources.OVERVIEW);
        String key = "";
        String name = "";
        for (List<String> row : overview.rows()) {
            if ("Key".equals(row.get(0))) {
                key = row.get(1);
            } else if ("Name".equals(row.get(0))) {
                name = row.get(1);
            }
        }
        return new DocumentModel.Metadata(doc.docNumber(), type.title(), type.name(), v.versionNo(), date(v.createdAt()), status,
                v.ownerRole(), key, name, context.get("baselineNo"), context.get("commitSha"));
    }

    private static @Nullable Integer integer(@Nullable String s) {
        try {
            return s == null ? null : Integer.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String date(java.time.Instant at) {
        return at.atOffset(ZoneOffset.UTC).toLocalDate().toString();
    }

    static String baseName(DocumentRow doc, VersionRow v) {
        return doc.docNumber().replaceAll("[^A-Za-z0-9_-]", "_") + "-v" + v.versionNo();
    }

    private void save(VersionRow v, DocumentFormat format, String fileName, byte[] content) {
        if (store.files(v.id()).stream().anyMatch(f -> f.fileName().equals(fileName))) {
            return; // a retried step: the file is already kept
        }
        StoredArtifact stored = artifacts.store("generated/" + v.projectId() + "/" + v.id() + "/" + Ids.newId() + "/" + fileName,
                new ByteArrayInputStream(content), content.length);
        store.insertFile(new FileRow(Ids.newId(), v.id(), format.name(), fileName, format.contentType(), stored.relativePath(),
                stored.sha256(), stored.sizeBytes(), clock.instant()));
    }

    private byte[] read(FileRow f) {
        try (InputStream in = artifacts.open(f.storagePath())) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // --- sandbox phases

    /**
     * Starts the phase's render run (once) and waits for it. Empty when the run has finished or
     * could not start (the reason is kept in the render detail and the missing format fails the version).
     */
    private Optional<JobOutcome> phase(JobContext context, VersionRow v, String step, String phase, List<String> commands) {
        UUID runId = renderRun(v, phase);
        if (runId == null) {
            try {
                UUID requester = context.requestedBy() == null ? v.generatedBy() : context.requestedBy();
                SandboxRuns.Started started = runs.startRenderRun(requester, v.projectId(), properties.renderImage(), commands,
                        context.jobId(), "doc:" + v.id() + ":" + phase);
                addRenderRun(v, phase, started.runId());
                context.stepStarted(step);
                return Optional.of(JobOutcome.paused(JobStatus.PAUSED_CHILD, "Waiting for the "
                        + phase.toLowerCase(java.util.Locale.ROOT) + " render run"));
            } catch (RuntimeException e) {
                store.appendDetail(v.id(), phase + " not rendered: " + e.getMessage());
                log.warn("Render run for {} of version {} could not start: {}", phase, v.id(), e.toString());
                return Optional.empty();
            }
        }
        SandboxRuns.RunInfo run = runs.run(runId).orElse(null);
        if (run != null && !"FINISHED".equals(run.status())) {
            return Optional.of(JobOutcome.paused(JobStatus.PAUSED_CHILD, "Waiting for render run " + runId));
        }
        if (run == null || !"EXITED".equals(run.outcome()) || run.exitCode() == null || run.exitCode() != 0) {
            store.appendDetail(v.id(), phase + " render run " + runId + " ended "
                    + (run == null ? "missing" : run.outcome() + (run.exitCode() == null ? "" : " (exit " + run.exitCode() + ")")));
        }
        return Optional.empty();
    }

    private @Nullable UUID renderRun(VersionRow v, String phase) {
        for (JsonNode n : json.readTree(v.renderRunsJson())) {
            if (phase.equals(n.path("phase").asString(""))) {
                return UUID.fromString(n.path("runId").asString());
            }
        }
        return null;
    }

    private void addRenderRun(VersionRow v, String phase, UUID runId) {
        ArrayNode list = (ArrayNode) json.readTree(v.renderRunsJson());
        ObjectNode n = list.addObject();
        n.put("phase", phase);
        n.put("runId", runId.toString());
        store.setRenderRuns(v.id(), json.writeValueAsString(list));
    }

    /** One render-diagram call per figure; a failing figure is noted and the others continue. */
    static List<String> diagramCommands(DocumentModel model) {
        List<String> out = new ArrayList<>();
        out.add("mkdir -p /workspace/reports/diagrams");
        for (DocumentModel.Figure f : model.figures()) {
            String kind = "MERMAID".equals(f.format()) ? "MERMAID" : "PLANTUML";
            String ext = "MERMAID".equals(kind) ? "mmd" : "puml";
            String base = safeBase(f.fileBase());
            out.add("timeout 180 render-diagram " + kind + " /workspace/render/diagrams/" + base + "." + ext
                    + " /workspace/reports/diagrams/" + base + " || echo '" + base + "' >> /workspace/reports/diagrams/failed.txt");
        }
        return out;
    }

    static List<String> pdfCommands() {
        return List.of("cd /workspace/work", "cp /workspace/render/document.docx document.docx",
                "timeout 300 soffice --headless --norestore --nolockcheck --convert-to pdf --outdir /workspace/reports document.docx");
    }

    private static String safeBase(String fileBase) {
        if (!fileBase.matches("figure-[0-9]{1,4}")) {
            throw new IllegalStateException("Unexpected figure file name " + fileBase);
        }
        return fileBase;
    }

    private void ingestDiagrams(VersionRow v, DocumentModel model) {
        UUID runId = renderRun(v, PHASE_DIAGRAMS);
        if (runId == null) {
            return;
        }
        Set<String> stored = new LinkedHashSet<>();
        runs.evidence(runId).forEach(e -> stored.add(e.name()));
        List<String> failed = new ArrayList<>();
        for (DocumentModel.Figure f : model.figures()) {
            String png = "reports/diagrams/" + f.fileBase() + ".png";
            String svg = "reports/diagrams/" + f.fileBase() + ".svg";
            if (!stored.contains(png) || !stored.contains(svg)) {
                failed.add("Figure " + f.number());
                continue;
            }
            byte[] pngBytes = evidence(runId, png);
            byte[] svgBytes = evidence(runId, svg);
            try {
                ImageChecks.requirePng(pngBytes);
            } catch (IllegalArgumentException e) {
                failed.add("Figure " + f.number() + " (not a PNG)");
                continue;
            }
            save(v, DocumentFormat.PNG, f.fileBase() + ".png", pngBytes);
            save(v, DocumentFormat.SVG, f.fileBase() + ".svg", svgBytes);
            save(v, DocumentFormat.DRAWIO, f.fileBase() + ".drawio", drawio.write(f.title(), svgBytes));
        }
        if (!failed.isEmpty()) {
            store.appendDetail(v.id(), "Diagrams not rendered: " + String.join(", ", failed));
        }
    }

    private byte[] evidence(UUID runId, String name) {
        try (InputStream in = runs.openEvidence(runId, name)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void renderOffice(VersionRow v, DocumentRow doc, DocumentType type, DocumentModel model) {
        Map<String, byte[]> images = new HashMap<>();
        for (FileRow f : store.files(v.id())) {
            if ("PNG".equals(f.format())) {
                images.put(f.fileName().substring(0, f.fileName().length() - 4), read(f));
            }
        }
        String base = baseName(doc, v);
        save(v, DocumentFormat.DOCX, base + ".docx", docx.render(templates.active(type, DocumentFormat.DOCX), model, images));
        if (type.formats(false).contains(DocumentFormat.PPTX)) {
            save(v, DocumentFormat.PPTX, base + ".pptx", slides.pptx(model, images));
        }
    }

    private void ingestPdf(VersionRow v, DocumentRow doc) {
        UUID runId = renderRun(v, PHASE_PDF);
        if (runId == null) {
            return;
        }
        boolean present = runs.evidence(runId).stream().anyMatch(e -> "reports/document.pdf".equals(e.name()));
        if (!present) {
            store.appendDetail(v.id(), "PDF not produced by the render run " + runId);
            return;
        }
        byte[] pdf = evidence(runId, "reports/document.pdf");
        if (pdf.length < 5 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            store.appendDetail(v.id(), "The render run's output is not a PDF");
            return;
        }
        save(v, DocumentFormat.PDF, baseName(doc, v) + ".pdf", pdf);
    }

    /** Sets the final status from the evidence gaps and the formats actually produced. */
    private VersionRow finish(VersionRow v, DocumentModel model) {
        Set<String> produced = new LinkedHashSet<>();
        Map<String, Integer> perFormat = new HashMap<>();
        for (FileRow f : store.files(v.id())) {
            produced.add(f.format());
            perFormat.merge(f.format(), 1, Integer::sum);
        }
        List<String> missing = new ArrayList<>();
        for (JsonNode n : json.readTree(v.formatsJson())) {
            String f = n.asString();
            int expected = DocumentFormat.valueOf(f).diagram() ? model.figures().size() : 1;
            if (perFormat.getOrDefault(f, 0) < expected) {
                missing.add(f);
            }
        }
        String status = !missing.isEmpty() ? "FAILED" : model.missingEvidence() > 0 ? "INCOMPLETE" : "COMPLETE";
        String detail = v.renderDetail();
        if (!missing.isEmpty()) {
            detail = (detail.isBlank() ? "" : detail + "; ") + "Formats not produced: " + String.join(", ", missing);
        }
        store.finishRender(v.id(), status, detail, clock.instant());
        return store.version(v.id()).orElseThrow();
    }

    // --- render run inputs

    @Override
    public Optional<Inputs> inputsFor(UUID runId) {
        Optional<VersionRow> found = store.versionByRenderRun(runId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        VersionRow v = found.get();
        String phase = null;
        for (JsonNode n : json.readTree(v.renderRunsJson())) {
            if (runId.toString().equals(n.path("runId").asString(""))) {
                phase = n.path("phase").asString("");
            }
        }
        List<FileRow> files = store.files(v.id());
        Map<String, FileRow> selected = new LinkedHashMap<>();
        if (PHASE_DIAGRAMS.equals(phase)) {
            for (FileRow f : files) {
                if ("PLANTUML".equals(f.format()) || "MERMAID".equals(f.format())) {
                    selected.put("diagrams/" + f.fileName(), f);
                }
            }
        } else if (PHASE_PDF.equals(phase)) {
            files.stream().filter(f -> "DOCX".equals(f.format())).findFirst().ifPresent(f -> selected.put("document.docx", f));
        }
        WorkspaceInput input = visitor -> {
            for (Map.Entry<String, FileRow> e : selected.entrySet()) {
                try (InputStream in = artifacts.open(e.getValue().storagePath())) {
                    visitor.file(e.getKey(), e.getValue().sizeBytes(), false, in);
                }
            }
        };
        return Optional.of(new Inputs(Map.of("render", input), List.of()));
    }

    static String sha256Hex(String s) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
