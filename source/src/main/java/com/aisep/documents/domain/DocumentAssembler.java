package com.aisep.documents.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import com.aisep.documents.domain.DocumentModel.Block;
import com.aisep.documents.domain.DocumentModel.Figure;
import com.aisep.documents.domain.DocumentModel.Paragraph;
import com.aisep.documents.domain.DocumentModel.Prose;
import com.aisep.documents.domain.DocumentModel.Reference;
import com.aisep.documents.domain.DocumentModel.Style;
import com.aisep.documents.domain.DocumentModel.Table;
import com.aisep.documents.domain.DocumentModel.Unavailable;
import com.aisep.documents.spi.DocumentSource.Dataset;
import com.aisep.documents.spi.DocumentSource.Diagram;

/**
 * Builds a {@link DocumentModel} from datasets and stored narrative only (SDD 10.2 step 1, BR-33).
 * A dataset that is missing or unavailable becomes an "Evidence not available" block with the reason
 * (FR-DGN-009); an available dataset without entries becomes "None recorded". Narrative is placed
 * only in sections that allow it and is shown with its sources and author.
 */
public final class DocumentAssembler {

    static final int MAX_CELL = 4000;
    static final int MAX_EVIDENCE_LISTED = 500;

    /** Narrative stored for a section. */
    public record SectionProse(String text, List<String> sources, String author, String writtenAt) {}

    private DocumentAssembler() {}

    public static DocumentModel assemble(DocumentType type, DocumentModel.Metadata meta, List<DocumentModel.Revision> revisions,
            Map<String, Dataset> datasets, Map<String, SectionProse> prose) {
        List<DocumentModel.Section> sections = new ArrayList<>();
        Map<String, Reference> references = new LinkedHashMap<>();
        Set<String> evidence = new LinkedHashSet<>();
        int figureNo = 0;
        int number = 0;
        int appendix = 0;
        for (DocumentType.Section s : type.sections()) {
            String sectionNumber = s.appendix() ? "Appendix " + (char) ('A' + appendix++) : String.valueOf(++number);
            List<Block> blocks = new ArrayList<>();
            if (s.standardText() != null) {
                blocks.add(Paragraph.of(s.standardText().replace("{title}", meta.title())
                        .replace("{project}", meta.projectName() + " (" + meta.projectKey() + ")")));
            }
            SectionProse p = s.prose() ? prose.get(s.key()) : null;
            if (p != null && !p.text().isBlank()) {
                blocks.add(new Prose(p.text().strip(), p.sources(), p.author(), p.writtenAt()));
            }
            for (String name : s.datasets()) {
                if (s.standardText() != null && "project.overview".equals(name)) {
                    // The introduction states the project; the overview table appears where a section asks for it.
                    Dataset d = datasets.get(name);
                    if (d != null && d.available()) {
                        reference(references, d);
                    }
                    continue;
                }
                Dataset d = datasets.get(name);
                if (d == null) {
                    blocks.add(new Unavailable(name, name, "No module supplies the records for \"" + name + "\"."));
                    continue;
                }
                if (!d.available()) {
                    blocks.add(new Unavailable(name, d.title(), d.unavailableReason() == null ? "" : d.unavailableReason()));
                    continue;
                }
                reference(references, d);
                evidence.addAll(d.evidence());
                if (d.empty()) {
                    blocks.add(Paragraph.of(d.title() + ": none recorded."));
                    continue;
                }
                if (!d.text().isBlank()) {
                    if (s.datasets().size() > 1 || !d.columns().isEmpty()) {
                        blocks.add(new Paragraph(d.title(), Style.HEADING));
                    }
                    blocks.addAll(paragraphs(d.text()));
                }
                if (!d.columns().isEmpty()) {
                    blocks.add(new Table(d.title(), d.columns(), d.rows().stream().map(DocumentAssembler::cells).toList()));
                }
                for (Diagram diagram : d.diagrams()) {
                    figureNo++;
                    blocks.add(new Figure(figureNo, diagram.key(), diagram.title(), diagram.format(), diagram.source(),
                            "figure-" + figureNo));
                }
            }
            sections.add(new DocumentModel.Section(sectionNumber, s.key(), s.title(), s.appendix(), blocks));
        }
        if (!evidence.isEmpty()) {
            List<String> listed = evidence.stream().limit(MAX_EVIDENCE_LISTED).toList();
            List<List<String>> rows = listed.stream().map(List::of).toList();
            List<Block> blocks = new ArrayList<>();
            blocks.add(Paragraph.of("Records this version was built from (" + evidence.size() + " in total"
                    + (evidence.size() > listed.size() ? "; the first " + listed.size() + " are listed" : "") + ")."));
            blocks.add(new Table("Evidence", List.of("Record"), rows));
            sections.add(new DocumentModel.Section("Appendix " + (char) ('A' + appendix), "evidence", "Evidence", true, blocks));
        }
        return new DocumentModel(meta, revisions, sections, new ArrayList<>(references.values()), new ArrayList<>(evidence));
    }

    private static void reference(Map<String, Reference> references, Dataset d) {
        references.computeIfAbsent(d.name(),
                n -> new Reference("R" + (references.size() + 1), d.title(), d.name(), d.version()));
    }

    private static List<String> cells(List<String> row) {
        return row.stream().map(c -> c == null ? "" : c.length() > MAX_CELL ? c.substring(0, MAX_CELL) + "…" : c).toList();
    }

    /**
     * Splits record text into paragraphs: blank lines separate paragraphs, lines starting with '#'
     * become sub-headings, '-' or '*' lines bullets, and fenced blocks code.
     */
    public static List<Paragraph> paragraphs(@Nullable String text) {
        List<Paragraph> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        StringBuilder current = new StringBuilder();
        StringBuilder code = null;
        for (String raw : text.replace("\r\n", "\n").split("\n", -1)) {
            String line = raw.stripTrailing();
            if (line.strip().startsWith("```")) {
                if (code == null) {
                    flush(out, current);
                    code = new StringBuilder();
                } else {
                    out.add(new Paragraph(code.toString().stripTrailing(), Style.CODE));
                    code = null;
                }
                continue;
            }
            if (code != null) {
                code.append(raw).append('\n');
                continue;
            }
            String t = line.strip();
            if (t.isEmpty()) {
                flush(out, current);
            } else if (t.startsWith("#")) {
                flush(out, current);
                out.add(new Paragraph(t.replaceFirst("^#+\\s*", ""), Style.HEADING));
            } else if (t.startsWith("- ") || t.startsWith("* ")) {
                flush(out, current);
                out.add(new Paragraph(t.substring(2).strip(), Style.BULLET));
            } else {
                if (!current.isEmpty()) {
                    current.append(' ');
                }
                current.append(t);
            }
        }
        if (code != null && !code.isEmpty()) {
            out.add(new Paragraph(code.toString().stripTrailing(), Style.CODE));
        }
        flush(out, current);
        return out;
    }

    private static void flush(List<Paragraph> out, StringBuilder current) {
        if (!current.isEmpty()) {
            out.add(Paragraph.of(current.toString()));
            current.setLength(0);
        }
    }
}
