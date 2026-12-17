package com.aisep.documents.infrastructure;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.util.Units;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.impl.xb.xmlschema.SpaceAttribute;
import org.jspecify.annotations.Nullable;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTText;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STFldCharType;
import org.springframework.stereotype.Component;

import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.domain.DocumentModel.Block;
import com.aisep.documents.domain.DocumentModel.Figure;
import com.aisep.documents.domain.DocumentModel.Paragraph;
import com.aisep.documents.domain.DocumentModel.Prose;
import com.aisep.documents.domain.DocumentModel.Table;
import com.aisep.documents.domain.DocumentModel.Unavailable;

/**
 * Renders DOCX from the active DOCX template with Apache POI XWPF (FR-DGN-004; decision D-175).
 * The template carries the page layout, styles, header and footer; {@code {{field}}} placeholders
 * are replaced with the document's metadata and the paragraph holding {@code {{body}}} is replaced
 * with the generated content: document control, revision history, contents, sections, references.
 * A placeholder split across differently formatted runs is merged into the paragraph's first run.
 */
@Component
public class DocxRenderer {

    public static final String BODY = "{{body}}";
    static final int MAX_IMAGE_WIDTH_PX = 600;

    /** Thrown when a template cannot be used. */
    public static final class TemplateInvalid extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TemplateInvalid(String message) {
            super(message);
        }
    }

    /** Checks that {@code template} is a DOCX with a {@code {{body}}} paragraph. */
    public void validate(byte[] template) {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(template))) {
            if (bodyParagraph(doc) == null) {
                throw new TemplateInvalid("The template has no paragraph containing {{body}}.");
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof TemplateInvalid t) {
                throw t;
            }
            throw new TemplateInvalid("The file is not a readable DOCX document.");
        }
    }

    /**
     * Renders the model. {@code images} maps a figure's file base to its PNG; a figure without one
     * shows its source with a note.
     */
    public byte[] render(byte[] template, DocumentModel model, Map<String, byte[]> images) {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(template));
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Map<String, String> fields = model.fields();
            replaceFields(doc, fields);
            XWPFParagraph anchor = bodyParagraph(doc);
            if (anchor == null) {
                throw new TemplateInvalid("The template has no paragraph containing {{body}}.");
            }
            new Writer(doc, anchor, images).write(model);
            doc.removeBodyElement(doc.getPosOfParagraph(anchor));
            doc.enforceUpdateFields();
            doc.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static @Nullable XWPFParagraph bodyParagraph(XWPFDocument doc) {
        for (XWPFParagraph p : doc.getParagraphs()) {
            if (p.getText().contains(BODY)) {
                return p;
            }
        }
        return null;
    }

    private static void replaceFields(XWPFDocument doc, Map<String, String> fields) {
        List<XWPFParagraph> all = new ArrayList<>(doc.getParagraphs());
        collectTables(doc.getTables(), all);
        for (XWPFHeader h : doc.getHeaderList()) {
            all.addAll(h.getParagraphs());
            collectTables(h.getTables(), all);
        }
        for (XWPFFooter f : doc.getFooterList()) {
            all.addAll(f.getParagraphs());
            collectTables(f.getTables(), all);
        }
        for (XWPFParagraph p : all) {
            String text = p.getText();
            if (!text.contains("{{") || text.contains(BODY)) {
                continue;
            }
            String replaced = text;
            for (Map.Entry<String, String> e : fields.entrySet()) {
                replaced = replaced.replace("{{" + e.getKey() + "}}", Texts.xmlSafe(e.getValue()));
            }
            if (replaced.equals(text)) {
                continue;
            }
            List<XWPFRun> runs = p.getRuns();
            if (runs.isEmpty()) {
                continue;
            }
            runs.getFirst().setText(replaced, 0);
            for (int i = runs.size() - 1; i > 0; i--) {
                p.removeRun(i);
            }
        }
    }

    private static void collectTables(List<XWPFTable> tables, List<XWPFParagraph> out) {
        for (XWPFTable t : tables) {
            for (XWPFTableRow r : t.getRows()) {
                for (XWPFTableCell c : r.getTableCells()) {
                    out.addAll(c.getParagraphs());
                    collectTables(c.getTables(), out);
                }
            }
        }
    }

    /** Inserts the generated content before the anchor paragraph, in order. */
    private static final class Writer {
        private final XWPFDocument doc;
        private final XWPFParagraph anchor;
        private final Map<String, byte[]> images;
        private int tableNo;

        Writer(XWPFDocument doc, XWPFParagraph anchor, Map<String, byte[]> images) {
            this.doc = doc;
            this.anchor = anchor;
            this.images = images;
        }

        void write(DocumentModel model) {
            heading("Document control", 1, false);
            DocumentModel.Metadata m = model.meta();
            table(null, List.of("Field", "Value"), List.of(
                    List.of("Document number", m.documentNumber()),
                    List.of("Title", m.title()),
                    List.of("Version", String.valueOf(m.version())),
                    List.of("Status", m.status()),
                    List.of("Owner role", m.ownerRole()),
                    List.of("Date", m.date()),
                    List.of("Project", m.projectName() + " (" + m.projectKey() + ")"),
                    List.of("Requirement baseline", m.baselineNo() == null ? "none" : m.baselineNo()),
                    List.of("Commit", m.commitSha() == null ? "none" : m.commitSha())), false);
            heading("Revision history", 1, false);
            table(null, List.of("Version", "Date", "Status", "Change"),
                    model.revisions().stream().map(r -> List.of(String.valueOf(r.version()), r.date(), r.status(), r.note()))
                            .toList(), false);
            heading("Contents", 1, false);
            toc(model);
            for (DocumentModel.Section s : model.sections()) {
                heading(s.number() + (s.appendix() ? ": " : " ") + s.title(), 1, true);
                for (Block b : s.blocks()) {
                    block(b);
                }
            }
            heading("References", 1, false);
            if (model.references().isEmpty()) {
                paragraph("No records were used.", null);
            }
            for (DocumentModel.Reference r : model.references()) {
                paragraph("[" + r.id() + "] " + r.title() + " — dataset " + r.dataset() + ", version " + r.version(), null);
            }
        }

        private XWPFParagraph newParagraph() {
            XmlCursor cursor = anchor.getCTP().newCursor();
            try {
                return doc.insertNewParagraph(cursor);
            } finally {
                cursor.close();
            }
        }

        private XWPFTable newTable() {
            XmlCursor cursor = anchor.getCTP().newCursor();
            try {
                return doc.insertNewTbl(cursor);
            } finally {
                cursor.close();
            }
        }

        private boolean style(XWPFParagraph p, String styleId) {
            if (doc.getStyles() != null && doc.getStyles().styleExist(styleId)) {
                p.setStyle(styleId);
                return true;
            }
            return false;
        }

        private void heading(String text, int level, boolean inToc) {
            XWPFParagraph p = newParagraph();
            boolean styled = style(p, inToc ? "Heading" + level : "TOCHeading") || style(p, "Heading" + level);
            XWPFRun r = p.createRun();
            r.setText(Texts.xmlSafe(text));
            if (!styled) {
                r.setBold(true);
                r.setFontSize(level == 1 ? 16 : 13);
            }
        }

        private XWPFParagraph paragraph(String text, @Nullable String styleId) {
            XWPFParagraph p = newParagraph();
            if (styleId != null) {
                style(p, styleId);
            }
            p.createRun().setText(Texts.xmlSafe(text));
            return p;
        }

        private void toc(DocumentModel model) {
            List<String> entries = new ArrayList<>();
            for (DocumentModel.Section s : model.sections()) {
                entries.add(s.number() + (s.appendix() ? ": " : " ") + s.title());
            }
            XWPFParagraph first = newParagraph();
            first.getCTP().addNewR().addNewFldChar().setFldCharType(STFldCharType.BEGIN);
            CTText instr = first.getCTP().addNewR().addNewInstrText();
            instr.setStringValue(" TOC \\o \"1-1\" \\h \\z \\u ");
            instr.setSpace(SpaceAttribute.Space.PRESERVE);
            first.getCTP().addNewR().addNewFldChar().setFldCharType(STFldCharType.SEPARATE);
            // Cached entries: shown until the field is updated (Word updates it on open; LibreOffice shows them).
            XWPFParagraph current = first;
            for (int i = 0; i < entries.size(); i++) {
                if (i > 0) {
                    current = newParagraph();
                }
                current.createRun().setText(Texts.xmlSafe(entries.get(i)));
            }
            current.getCTP().addNewR().addNewFldChar().setFldCharType(STFldCharType.END);
        }

        private void block(Block b) {
            switch (b) {
                case Paragraph p -> paragraphBlock(p);
                case Table t -> table(t.title(), t.columns(), t.rows(), true);
                case Figure f -> figure(f);
                case Unavailable u -> {
                    XWPFParagraph p = newParagraph();
                    XWPFRun lead = p.createRun();
                    lead.setBold(true);
                    lead.setColor("C00000");
                    lead.setText("Evidence not available — ");
                    XWPFRun reason = p.createRun();
                    reason.setText(Texts.xmlSafe(u.reason() + " (" + u.title() + ")"));
                }
                case Prose p -> {
                    for (Paragraph para : com.aisep.documents.domain.DocumentAssembler.paragraphs(p.text())) {
                        paragraphBlock(para);
                    }
                    XWPFParagraph note = newParagraph();
                    XWPFRun r = note.createRun();
                    r.setItalic(true);
                    r.setFontSize(9);
                    r.setText(Texts.xmlSafe("Narrative written by " + p.author() + " on " + p.writtenAt() + " from: "
                            + String.join(", ", p.sources())));
                }
            }
        }

        private void paragraphBlock(Paragraph p) {
            switch (p.style()) {
                case HEADING -> heading(p.text(), 2, false);
                case BULLET -> {
                    XWPFParagraph para = newParagraph();
                    boolean styled = style(para, "ListBullet");
                    para.createRun().setText(Texts.xmlSafe((styled ? "" : "• ") + p.text()));
                }
                case CODE -> {
                    XWPFParagraph para = newParagraph();
                    XWPFRun r = para.createRun();
                    r.setFontFamily("Courier New");
                    r.setFontSize(9);
                    String[] lines = Texts.xmlSafe(p.text()).split("\n", -1);
                    for (int i = 0; i < lines.length; i++) {
                        if (i > 0) {
                            r.addBreak();
                        }
                        r.setText(lines[i], i);
                    }
                }
                case NORMAL -> paragraph(p.text(), null);
            }
        }

        private void caption(String text) {
            XWPFParagraph p = newParagraph();
            boolean styled = style(p, "Caption");
            XWPFRun r = p.createRun();
            r.setText(Texts.xmlSafe(text));
            if (!styled) {
                r.setItalic(true);
            }
        }

        private void table(@Nullable String title, List<String> columns, List<List<String>> rows, boolean numbered) {
            if (title != null && numbered) {
                caption("Table " + (++tableNo) + ": " + title);
            }
            XWPFTable t = newTable();
            if (doc.getStyles() != null && doc.getStyles().styleExist("TableGrid")) {
                t.setStyleID("TableGrid");
            }
            t.setWidth("100%");
            XWPFTableRow header = t.getRow(0);
            for (int i = 0; i < columns.size(); i++) {
                XWPFTableCell c = i == 0 ? header.getCell(0) : header.addNewTableCell();
                cell(c, columns.get(i), true);
            }
            header.setRepeatHeader(true);
            for (List<String> row : rows) {
                XWPFTableRow r = t.createRow();
                for (int i = 0; i < columns.size(); i++) {
                    XWPFTableCell c = r.getCell(i) == null ? r.addNewTableCell() : r.getCell(i);
                    cell(c, i < row.size() ? row.get(i) : "", false);
                }
            }
            // An empty paragraph after the table keeps consecutive tables apart.
            newParagraph();
        }

        private static void cell(XWPFTableCell c, String text, boolean bold) {
            XWPFParagraph p = c.getParagraphs().isEmpty() ? c.addParagraph() : c.getParagraphs().getFirst();
            String[] lines = Texts.xmlSafe(text).split("\n", -1);
            XWPFRun r = p.createRun();
            r.setBold(bold);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    r.addBreak();
                }
                r.setText(lines[i], i);
            }
        }

        private void figure(Figure f) {
            byte[] png = images.get(f.fileBase());
            if (png != null) {
                try {
                    int[] size = Texts.pngSize(png);
                    double scale = size[0] > MAX_IMAGE_WIDTH_PX ? (double) MAX_IMAGE_WIDTH_PX / size[0] : 1.0;
                    XWPFParagraph p = newParagraph();
                    p.createRun().addPicture(new ByteArrayInputStream(png), PictureType.PNG, f.fileBase() + ".png",
                            Units.pixelToEMU((int) Math.round(size[0] * scale)),
                            Units.pixelToEMU((int) Math.round(size[1] * scale)));
                    caption("Figure " + f.number() + ": " + f.title());
                    return;
                } catch (IOException | InvalidFormatException | IllegalArgumentException e) {
                    // fall through to the source listing
                }
            }
            paragraph("Figure " + f.number() + " (" + f.title() + ") has no rendered image in this version; its "
                    + f.format() + " source follows.", null);
            paragraphBlock(new Paragraph(f.source(), DocumentModel.Style.CODE));
            caption("Figure " + f.number() + ": " + f.title());
        }
    }
}
