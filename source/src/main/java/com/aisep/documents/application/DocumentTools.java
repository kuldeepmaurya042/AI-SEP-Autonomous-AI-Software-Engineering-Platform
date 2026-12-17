package com.aisep.documents.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.documents.domain.DocumentType;
import com.aisep.documents.spi.DocumentSource.Dataset;
import com.aisep.shared.AisepException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Documentation agent tools (SDD 6.4, 10.2). {@code read_documents} shows the document types, their
 * sections and the records behind a section; {@code generate_document_section} saves narrative
 * written from those records (BR-33); {@code render_document} generates a new version, whose tables,
 * numbers and results always come from records.
 */
@Component
class DocumentTools implements ToolProvider {

    static final int MAX_RECORD_TEXT = 60_000;

    private final DocumentService documents;
    private final DocumentSources sources;
    private final JsonMapper json;

    DocumentTools(DocumentService documents, DocumentSources sources, JsonMapper json) {
        this.documents = documents;
        this.sources = sources;
        this.json = json;
    }

    private static final String TYPES = String.join(",", java.util.Arrays.stream(DocumentType.values())
            .map(t -> "\"" + t.name() + "\"").toList());

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("read_documents", "Reads document generation state: part 'types' (every type with its sections and "
                        + "the records each section uses), 'documents' (generated documents and their status), or 'records' "
                        + "with a type and section key (the records a section is built from, to write its narrative).", """
                        {"type":"object","properties":{"part":{"type":"string","enum":["types","documents","records"]},
                         "type":{"type":"string","enum":[%s]},"section":{"type":"string"}},"required":["part"]}"""
                        .formatted(TYPES), Operation.GENERATED_DOCUMENT_READ,
                        Set.of(ContentScope.REQ_DOCS, ContentScope.SOURCE_CODE)),
                new Tool("generate_document_section", "Saves narrative for a section that takes narrative, written only from "
                        + "the records the section lists; name those record sets in 'sources'. Never state results, numbers "
                        + "or findings the records do not contain.", """
                        {"type":"object","properties":{"type":{"type":"string","enum":[%s]},"section":{"type":"string"},
                         "text":{"type":"string"},"sources":{"type":"array","items":{"type":"string"}}},
                         "required":["type","section","text","sources"]}""".formatted(TYPES),
                        Operation.DOCUMENT_GENERATE, Set.of()),
                new Tool("render_document", "Generates a new version of a document from the current records and the saved "
                        + "narrative, in every format the type defines; returns its status and evidence gaps when done.", """
                        {"type":"object","properties":{"type":{"type":"string","enum":[%s]},"changeNote":{"type":"string"}},
                         "required":["type"]}""".formatted(TYPES), Operation.DOCUMENT_GENERATE, Set.of()));
    }

    private static @Nullable String opt(JsonNode n, String field) {
        return n.path(field).isString() && !n.path(field).asString().isBlank() ? n.path(field).asString().strip() : null;
    }

    @Override
    public Result execute(Invocation inv) {
        JsonNode in;
        try {
            in = json.readTree(inv.inputJson());
        } catch (RuntimeException e) {
            return Result.error("The input is not valid JSON.");
        }
        try {
            return switch (inv.toolKey()) {
                case "read_documents" -> read(inv, in);
                case "generate_document_section" -> {
                    List<String> named = new ArrayList<>();
                    in.path("sources").forEach(s -> named.add(s.asString("")));
                    var row = documents.writeProse(inv.userId(), inv.projectId(), in.path("type").asString(""),
                            new DocumentService.ProseInput(in.path("section").asString(""), in.path("text").asString(""), named),
                            inv.sessionId());
                    yield Result.platform("Narrative saved for section " + row.sectionKey() + " of " + row.documentType()
                            + "; it is used the next time the document is rendered.");
                }
                case "render_document" -> {
                    var g = documents.generate(inv.userId(), inv.projectId(), in.path("type").asString(""), opt(in, "changeNote"),
                            inv.sessionId(), inv.jobId(), "tool:" + inv.sessionId() + ":" + UUID.randomUUID());
                    yield Result.started(g.jobId(), "Generating version " + g.versionNo() + ".");
                }
                default -> Result.error("Unknown tool " + inv.toolKey() + ".");
            };
        } catch (AccessDenied e) {
            return Result.error("Not done: the requester may not generate this document type.");
        } catch (AisepException e) {
            return Result.error("Not done: " + e.getMessage());
        }
    }

    private Result read(Invocation inv, JsonNode in) {
        String part = in.path("part").asString("");
        return switch (part) {
            case "types" -> Result.platform(json.writeValueAsString(documents.types(inv.userId())));
            case "documents" -> Result.platform(json.writeValueAsString(documents.list(inv.projectId())));
            case "records" -> {
                DocumentType type = DocumentService.type(in.path("type").asString(""));
                DocumentType.Section section = type.section(in.path("section").asString(""));
                if (section == null) {
                    yield Result.error("The " + type.title() + " has no section " + in.path("section").asString("") + ".");
                }
                StringBuilder sb = new StringBuilder();
                sb.append("Records of section ").append(section.key()).append(" (").append(section.title()).append(")")
                        .append(section.prose() ? "; it takes narrative" : "; it is built from records only").append(".\n");
                for (String name : section.datasets()) {
                    Dataset d = sources.dataset(inv.projectId(), name);
                    sb.append("\n## ").append(name).append(" — ").append(d.title()).append('\n');
                    if (!d.available()) {
                        sb.append("Not available: ").append(d.unavailableReason()).append('\n');
                        continue;
                    }
                    if (!d.text().isBlank()) {
                        sb.append(d.text()).append('\n');
                    }
                    if (!d.columns().isEmpty()) {
                        sb.append(String.join(" | ", d.columns())).append('\n');
                        d.rows().forEach(r -> sb.append(String.join(" | ", r)).append('\n'));
                    }
                    d.diagrams().forEach(g -> sb.append("Diagram ").append(g.key()).append(": ").append(g.title()).append('\n'));
                    if (d.empty()) {
                        sb.append("None recorded.\n");
                    }
                }
                String out = sb.length() > MAX_RECORD_TEXT ? sb.substring(0, MAX_RECORD_TEXT) + "\n[truncated]" : sb.toString();
                yield Result.data(out, "records", type.name() + "/" + section.key(),
                        Set.of(ContentScope.REQ_DOCS, ContentScope.SOURCE_CODE));
            }
            default -> Result.error("Unknown part " + part + ".");
        };
    }

    @Override
    public Result childFinished(Invocation invocation, UUID childJobId, String status, @Nullable String resultJson) {
        var v = documents.versionByJob(childJobId).orElse(null);
        if (v == null) {
            return Result.error("The generation job ended with status " + status + ".");
        }
        String msg = "Version " + v.versionNo() + " is " + v.status()
                + (v.missingEvidence() > 0 ? " with " + v.missingEvidence() + " section part(s) marked \"Evidence not available\""
                        : "")
                + (v.renderDetail().isBlank() ? "." : ". " + v.renderDetail());
        return "SUCCEEDED".equals(status) ? Result.platform(msg) : Result.error("The generation job ended with status " + status
                + ". " + msg);
    }
}
