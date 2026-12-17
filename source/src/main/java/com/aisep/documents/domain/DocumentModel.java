package com.aisep.documents.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * A document assembled purely from stored records (SDD 10.2 step 1), independent of any output
 * format. Every renderer works from this model, so all formats carry the same content.
 */
public record DocumentModel(Metadata meta, List<Revision> revisions, List<Section> sections, List<Reference> references,
        List<String> evidence) {

    public DocumentModel {
        revisions = List.copyOf(revisions);
        sections = List.copyOf(sections);
        references = List.copyOf(references);
        evidence = List.copyOf(evidence);
    }

    /** FR-DGN-003 metadata. */
    public record Metadata(String documentNumber, String title, String type, int version, String date, String status,
            String ownerRole, String projectKey, String projectName, @Nullable String baselineNo, @Nullable String commitSha) {}

    public record Revision(int version, String date, String status, String note) {}

    public record Section(String number, String key, String title, boolean appendix, List<Block> blocks) {
        public Section {
            blocks = List.copyOf(blocks);
        }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({@JsonSubTypes.Type(value = Paragraph.class, name = "PARAGRAPH"),
        @JsonSubTypes.Type(value = Table.class, name = "TABLE"), @JsonSubTypes.Type(value = Figure.class, name = "FIGURE"),
        @JsonSubTypes.Type(value = Unavailable.class, name = "UNAVAILABLE"), @JsonSubTypes.Type(value = Prose.class, name = "PROSE")})
    public sealed interface Block permits Paragraph, Table, Figure, Unavailable, Prose {}

    public enum Style { NORMAL, HEADING, BULLET, CODE }

    public record Paragraph(String text, Style style) implements Block {
        public static Paragraph of(String text) {
            return new Paragraph(text, Style.NORMAL);
        }
    }

    public record Table(String title, List<String> columns, List<List<String>> rows) implements Block {
        public Table {
            columns = List.copyOf(columns);
            rows = rows.stream().map(List::copyOf).toList();
        }
    }

    /**
     * A diagram: its source (PLANTUML or MERMAID) and the base name of its rendered files
     * ({@code fileBase}.png, .svg).
     */
    public record Figure(int number, String key, String title, String format, String source, String fileBase)
            implements Block {}

    /** "Evidence not available — reason" (FR-DGN-009). */
    public record Unavailable(String dataset, String title, String reason) implements Block {}

    /** Narrative written from named records (by a person or the Documentation agent), always shown with its sources. */
    public record Prose(String text, List<String> sources, String author, String writtenAt) implements Block {
        public Prose {
            sources = List.copyOf(sources);
        }
    }

    public record Reference(String id, String title, String dataset, String version) {}

    /** Number of "Evidence not available" blocks; the document cannot be COMPLETE while it is above zero. */
    @JsonIgnore
    public int missingEvidence() {
        int n = 0;
        for (Section s : sections) {
            for (Block b : s.blocks()) {
                if (b instanceof Unavailable) {
                    n++;
                }
            }
        }
        return n;
    }

    @JsonIgnore
    public List<Figure> figures() {
        List<Figure> out = new ArrayList<>();
        for (Section s : sections) {
            for (Block b : s.blocks()) {
                if (b instanceof Figure f) {
                    out.add(f);
                }
            }
        }
        return out;
    }

    @JsonIgnore
    public List<Table> tables() {
        List<Table> out = new ArrayList<>();
        for (Section s : sections) {
            for (Block b : s.blocks()) {
                if (b instanceof Table t) {
                    out.add(t);
                }
            }
        }
        return out;
    }

    /** The same model with a different status (set once the render outcome is known). */
    public DocumentModel withStatus(String status) {
        Metadata m = new Metadata(meta.documentNumber(), meta.title(), meta.type(), meta.version(), meta.date(), status,
                meta.ownerRole(), meta.projectKey(), meta.projectName(), meta.baselineNo(), meta.commitSha());
        List<Revision> revs = new ArrayList<>(revisions);
        if (!revs.isEmpty() && revs.getLast().version() == meta.version()) {
            Revision last = revs.removeLast();
            revs.add(new Revision(last.version(), last.date(), status, last.note()));
        }
        return new DocumentModel(m, revs, sections, references, evidence);
    }

    /** Values for the {{field}} placeholders of templates. */
    @JsonIgnore
    public Map<String, String> fields() {
        return Map.ofEntries(
                Map.entry("documentNumber", meta.documentNumber()),
                Map.entry("title", meta.title()),
                Map.entry("version", String.valueOf(meta.version())),
                Map.entry("date", meta.date()),
                Map.entry("status", meta.status()),
                Map.entry("ownerRole", meta.ownerRole()),
                Map.entry("projectKey", meta.projectKey()),
                Map.entry("projectName", meta.projectName()),
                Map.entry("baseline", meta.baselineNo() == null ? "none" : meta.baselineNo()),
                Map.entry("commit", meta.commitSha() == null ? "none" : meta.commitSha()));
    }
}
