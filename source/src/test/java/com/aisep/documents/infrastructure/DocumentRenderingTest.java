package com.aisep.documents.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.aisep.documents.domain.DocumentAssembler;
import com.aisep.documents.domain.DocumentFormat;
import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.domain.DocumentType;
import com.aisep.documents.spi.DocumentSource.Dataset;
import com.aisep.documents.spi.DocumentSource.Diagram;

/**
 * Every type renders in every format produced in process (DOCX, Markdown, HTML, text, XLSX, CSV,
 * PPTX, Draw.io) from the shipped default templates, with complete and with missing evidence. PDF,
 * PNG and SVG come from the render sandbox and are covered by DocumentsIT.
 */
class DocumentRenderingTest {

    static final Path SAMPLES = Path.of("target", "document-samples");
    static final byte[] PNG = png();

    final DocxRenderer docx = new DocxRenderer();
    final TemplateTextRenderer text = new TemplateTextRenderer();
    final SheetRenderer sheets = new SheetRenderer();
    final SlideRenderer slides = new SlideRenderer();
    final DrawioWriter drawio = new DrawioWriter();

    static byte[] template(String name) {
        try (InputStream in = DocumentRenderingTest.class.getResourceAsStream("/documents/templates/" + name)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A 1x1 PNG. */
    static byte[] png() {
        return java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==");
    }

    static Map<String, Dataset> datasets(DocumentType type, boolean complete) {
        Map<String, Dataset> out = new LinkedHashMap<>();
        int i = 0;
        for (String name : type.datasets()) {
            i++;
            if (!complete && i % 2 == 0) {
                out.put(name, Dataset.unavailable(name, name, "No records for " + name + " | yet"));
                continue;
            }
            List<Diagram> diagrams = name.startsWith("architecture.") && !name.endsWith("adrs") && !name.endsWith("change_requests")
                    ? List.of(new Diagram("d" + i, "Diagram " + i, i % 3 == 0 ? "MERMAID" : "PLANTUML",
                            i % 3 == 0 ? "graph TD; A-->B;" : "@startuml\nA -> B\n@enduml"))
                    : List.of();
            out.put(name, Dataset.of(name, "Records of " + name, List.of("Key", "Text | pipe", "Value"),
                    List.of(List.of("K-1", "First line\nsecond line", "=SUM(A1)"), List.of("K-2", "<script>alert(1)</script>", "@x")),
                    "# Heading in " + name + "\n\nText from the records & more.\n\n- point one\n\n```\ncode()\n```", diagrams,
                    List.of("run:" + i, "ADR-00" + i)));
        }
        return out;
    }

    static DocumentModel model(DocumentType type, boolean complete) {
        Map<String, DocumentAssembler.SectionProse> prose = new LinkedHashMap<>();
        for (DocumentType.Section s : type.sections()) {
            if (s.prose()) {
                prose.put(s.key(), new DocumentAssembler.SectionProse("Narrative for " + s.title() + ".\n\n- based on records",
                        s.datasets(), "the Documentation agent", "2026-11-11"));
            }
        }
        DocumentModel.Metadata meta = new DocumentModel.Metadata(type.documentNumber("SHOP"), type.title(), type.name(), 2,
                "2026-11-11", complete ? "COMPLETE" : "INCOMPLETE", "Documentation", "SHOP", "Coffee <shop> & \"bar\"", "3",
                "0123456789abcdef");
        return DocumentAssembler.assemble(type, meta, List.of(new DocumentModel.Revision(1, "2026-11-01", "COMPLETE", "First"),
                new DocumentModel.Revision(2, "2026-11-11", meta.status(), "Second")), datasets(type, complete), prose);
    }

    @ParameterizedTest
    @EnumSource(DocumentType.class)
    @Tag("FR-DGN-002") @Tag("FR-DGN-003") @Tag("FR-DGN-004")
    void everyTypeRendersInEveryInProcessFormat(DocumentType type) throws Exception {
        for (boolean complete : List.of(true, false)) {
            DocumentModel m = model(type, complete);
            assertThat(m.missingEvidence() > 0).isEqualTo(!complete);
            Map<String, byte[]> images = new LinkedHashMap<>();
            m.figures().forEach(f -> images.put(f.fileBase(), PNG));
            Files.createDirectories(SAMPLES);
            String base = SAMPLES.resolve(type.documentNumber("SHOP") + (complete ? "" : "-gaps")).toString();

            byte[] d = docx.render(template("default.docx"), m, images);
            Files.write(Path.of(base + ".docx"), d);
            try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(d))) {
                String all = String.join("\n", doc.getParagraphs().stream().map(XWPFParagraph::getText).toList());
                assertThat(all).contains(type.title()).contains("Revision history").contains("Contents").contains("References")
                        .doesNotContain("{{");
                assertThat(doc.getHeaderList().getFirst().getText()).contains(type.documentNumber("SHOP"));
                assertThat(doc.getTables().size()).isGreaterThanOrEqualTo(2);
                long pictures = doc.getParagraphs().stream().flatMap(p -> p.getRuns().stream())
                        .mapToLong(r -> r.getEmbeddedPictures().size()).sum();
                assertThat(pictures).isEqualTo(m.figures().size());
                if (!complete) {
                    assertThat(all).contains("Evidence not available — ");
                }
                for (DocumentModel.Section s : m.sections()) {
                    assertThat(all).contains(s.title());
                }
            }

            String md = text.render(DocumentFormat.MARKDOWN, new String(template("default.md"), StandardCharsets.UTF_8), m);
            Files.writeString(Path.of(base + ".md"), md);
            assertThat(md).startsWith("# " + type.title()).contains("## Revision history").contains("Text \\| pipe")
                    .contains("First line<br>second line").doesNotContain("[#").doesNotContain("[(");
            if (!complete) {
                assertThat(md).contains("**Evidence not available —** No records for");
            }
            m.figures().forEach(f -> assertThat(md).contains("(" + f.fileBase() + ".svg)"));

            String html = text.render(DocumentFormat.HTML, new String(template("default.html"), StandardCharsets.UTF_8), m);
            Files.writeString(Path.of(base + ".html"), html);
            assertThat(html).contains("<h1>" + type.title().replace("&", "&amp;") + "</h1>").contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                    .doesNotContain("<script>alert(1)").contains("Coffee &lt;shop&gt; &amp; &quot;bar&quot;");

            String txt = text.render(DocumentFormat.TEXT, new String(template("default.txt"), StandardCharsets.UTF_8), m);
            Files.writeString(Path.of(base + ".txt"), txt);
            assertThat(txt).contains("REVISION HISTORY").contains("REFERENCES").doesNotContain("[#");

            byte[] x = sheets.xlsx(m);
            try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(x))) {
                assertThat(wb.getSheetAt(0).getSheetName()).isEqualTo("Document");
                assertThat(wb.getNumberOfSheets()).isEqualTo(2 + m.tables().size() + (complete ? 0 : 1));
                Set<String> values = new HashSet<>();
                wb.forEach(sh -> sh.forEach(r -> r.forEach(c -> values.add(c.getStringCellValue()))));
                assertThat(values).contains("'=SUM(A1)", "'@x").doesNotContain("=SUM(A1)");
            }

            if (type.primaryDataset() != null) {
                Dataset primary = datasets(type, true).get(type.primaryDataset());
                String csv = new String(sheets.csv(primary.columns(), primary.rows()), StandardCharsets.UTF_8);
                assertThat(csv).startsWith("﻿\"Key\",\"Text | pipe\",\"Value\"\r\n").contains("\"'=SUM(A1)\"");
            }

            if (type.formats(false).contains(DocumentFormat.PPTX)) {
                byte[] p = slides.pptx(m, images);
                Files.write(Path.of(base + ".pptx"), p);
                try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(p))) {
                    assertThat(ppt.getSlides().size()).isGreaterThanOrEqualTo(type.sections().size());
                }
            }

            for (DocumentModel.Figure f : m.figures()) {
                byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"120px\" height=\"80px\"><rect/></svg>"
                        .getBytes(StandardCharsets.UTF_8);
                byte[] io = drawio.write(f.title() + " <&>", svg);
                var parsed = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(io));
                assertThat(parsed.getDocumentElement().getTagName()).isEqualTo("mxfile");
                assertThat(new String(io, StandardCharsets.UTF_8)).contains("image=data:image/svg+xml,")
                        .contains("width=\"120\" height=\"80\"");
            }
        }
    }

    @Test
    @Tag("FR-DGN-005")
    void templatesAreValidatedAndThymeleafRefusesCodeExecution() {
        docx.validate(template("default.docx"));
        assertThatThrownBy(() -> docx.validate("not a docx".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(DocxRenderer.TemplateInvalid.class);
        DocumentModel m = model(DocumentType.SRS, true);
        // Thymeleaf 3.1 restricts expressions: no static class access, no object creation.
        for (String evil : List.of("[(${T(java.lang.Runtime).getRuntime().exec('id')})]",
                "[(${new java.io.File('/etc/passwd')})]", "[(${@java.lang.Runtime@getRuntime()})]",
                "[(${#ctx.getClass().forName('java.lang.Runtime')})]")) {
            assertThatThrownBy(() -> text.render(DocumentFormat.MARKDOWN, evil, m)).as(evil)
                    .isInstanceOf(TemplateTextRenderer.TemplateFailed.class);
        }
        for (String evil : List.of("<p th:text=\"${@java.lang.Runtime@getRuntime().exec('id')}\">x</p>",
                "<p th:text=\"${new java.io.File('/etc/passwd')}\">x</p>",
                "<p th:text=\"${fmt.getClass().forName('java.lang.Runtime')}\">x</p>",
                "<p th:text=\"${doc.getClass().getClassLoader()}\">x</p>",
                "<p th:utext=\"${#ctx.getClass().forName('java.lang.Runtime')}\">x</p>")) {
            assertThatThrownBy(() -> text.render(DocumentFormat.HTML, evil, m)).as(evil)
                    .isInstanceOf(TemplateTextRenderer.TemplateFailed.class).hasMessageContaining("forbidden");
        }
        assertThatThrownBy(() -> text.render(DocumentFormat.PDF, "x", m)).isInstanceOf(IllegalArgumentException.class);
        assertThat(text.render(DocumentFormat.TEXT, "[(${doc.fields.title})] [(${fmt.row(doc.sections[0].blocks[0].text == null ? "
                + "{} : {'a','b'})})]", m)).startsWith("Software Requirements Specification");
    }

    @Test
    void helpers() {
        assertThat(Texts.xmlSafe("a\u0001b\u0000c\td")).isEqualTo("abc\td");
        assertThat(Texts.formulaSafe("+1")).isEqualTo("'+1");
        assertThat(Texts.pngSize(PNG)).containsExactly(1, 1);
        assertThatThrownBy(() -> ImageChecks.requirePng("GIF89a".getBytes(StandardCharsets.US_ASCII)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(SheetRenderer.sheetName("a/b:c*?[x]", new HashSet<>())).isEqualTo("a b c   x");
        Set<String> used = new HashSet<>();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            names.add(SheetRenderer.sheetName("A very long table title that goes on and on", used));
        }
        assertThat(names).doesNotHaveDuplicates().allMatch(n -> n.length() <= 31);
        assertThat(DrawioWriter.size("<svg viewBox=\"0 0 300 200\">")).containsExactly(300.0, 200.0);
        assertThat(DrawioWriter.size("<svg>")).containsExactly(800.0, 600.0);
        assertThat(new TemplateTextRenderer.Formatter().indent("a\nb")).isEqualTo("    a\n    b");
    }
}
