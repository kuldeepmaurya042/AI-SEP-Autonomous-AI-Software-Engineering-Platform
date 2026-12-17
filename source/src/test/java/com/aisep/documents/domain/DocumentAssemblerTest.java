package com.aisep.documents.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.aisep.access.api.Capability;
import com.aisep.documents.domain.DocumentModel.Prose;
import com.aisep.documents.domain.DocumentModel.Style;
import com.aisep.documents.domain.DocumentModel.Unavailable;
import com.aisep.documents.spi.DocumentSource.Dataset;
import com.aisep.documents.spi.DocumentSource.Diagram;

class DocumentAssemblerTest {

    static DocumentModel.Metadata meta(DocumentType t) {
        return new DocumentModel.Metadata("SHOP-" + t.abbreviation() + "-001", t.title(), t.name(), 1, "2026-11-11", "COMPLETE",
                "Documentation", "SHOP", "Coffee shop", "1", "abc");
    }

    @Test
    @Tag("FR-DGN-001")
    void the24TypesAndWhoMayGenerateThem() {
        assertThat(DocumentType.values()).hasSize(24);
        Set<String> abbreviations = new HashSet<>();
        for (DocumentType t : DocumentType.values()) {
            assertThat(t.capabilities()).contains(Capability.DOCUMENTATION);
            assertThat(abbreviations.add(t.abbreviation())).as(t.abbreviation()).isTrue();
            assertThat(t.sections().getFirst().key()).isEqualTo("introduction");
        }
        for (DocumentType t : List.of(DocumentType.SRS, DocumentType.SDD, DocumentType.ADR, DocumentType.DB_DESIGN,
                DocumentType.API_DOC)) {
            assertThat(t.capabilities()).isEqualTo(EnumSet.of(Capability.ARCHITECT, Capability.DOCUMENTATION));
        }
        for (DocumentType t : List.of(DocumentType.TEST_PLAN, DocumentType.TEST_SUMMARY_REPORT, DocumentType.TEST_EXECUTION_REPORT,
                DocumentType.TEST_CASE_SPEC, DocumentType.PERFORMANCE_TEST_REPORT, DocumentType.DEFECT_REPORT)) {
            assertThat(t.capabilities()).isEqualTo(EnumSet.of(Capability.TESTER, Capability.DOCUMENTATION));
        }
        for (DocumentType t : List.of(DocumentType.SECURITY_ASSESSMENT, DocumentType.RISK_ASSESSMENT)) {
            assertThat(t.capabilities()).isEqualTo(EnumSet.of(Capability.SECURITY_TESTER, Capability.DOCUMENTATION));
        }
        assertThat(DocumentType.USER_MANUAL.capabilities()).containsExactly(Capability.DOCUMENTATION);
        assertThat(DocumentType.SRS.documentNumber("SHOP")).isEqualTo("SHOP-SRS-001");
    }

    @Test
    @Tag("FR-DGN-002")
    void formatsEachTypeDefines() {
        assertThat(DocumentType.SRS.formats(false)).containsExactly(DocumentFormat.DOCX, DocumentFormat.PDF, DocumentFormat.MARKDOWN,
                DocumentFormat.HTML, DocumentFormat.TEXT, DocumentFormat.XLSX, DocumentFormat.CSV);
        assertThat(DocumentType.SDD.formats(true)).contains(DocumentFormat.PNG, DocumentFormat.SVG, DocumentFormat.DRAWIO)
                .doesNotContain(DocumentFormat.CSV, DocumentFormat.PPTX);
        assertThat(DocumentType.PROJECT_STATUS_REPORT.formats(false)).contains(DocumentFormat.PPTX, DocumentFormat.CSV);
        assertThat(DocumentFormat.PDF.sandboxed()).isTrue();
        assertThat(DocumentFormat.DOCX.sandboxed()).isFalse();
        assertThat(DocumentFormat.PLANTUML.diagram()).isTrue();
        assertThat(DocumentFormat.HTML.contentType()).startsWith("text/html");
    }

    @Test
    @Tag("FR-DGN-009") @Tag("BR-33")
    void gapsAreMarkedAndNarrativeStaysWhereItIsAllowed() {
        DocumentType t = DocumentType.SDD;
        Map<String, Dataset> data = new HashMap<>();
        data.put("project.overview", Dataset.table("project.overview", "Project", List.of("Field", "Value"),
                List.of(List.of("Key", "SHOP")), List.of()));
        data.put("architecture.system_context", Dataset.of("architecture.system_context", "System context",
                List.of("Statement", "Basis", "Requirements"), List.of(List.of("Customers register", "CONFIRMED_REQUIREMENT", "FR-001")),
                "# Context\n\nCustomers use\nthe shop.\n\n- web\n- mobile\n\n```\ncode\n```",
                List.of(new Diagram("ctx", "Context", "PLANTUML", "@startuml\nA -> B\n@enduml")), List.of("architecture:SYSTEM_CONTEXT:v1")));
        data.put("architecture.adrs", Dataset.unavailable("architecture.adrs", "ADRs", "No architecture decision has been recorded."));
        data.put("scm.repository", Dataset.table("scm.repository", "Repository", List.of("Item", "Value"), List.of(), List.of()));
        Map<String, DocumentAssembler.SectionProse> prose = Map.of(
                "context", new DocumentAssembler.SectionProse("The shop has customers.", List.of("architecture.system_context"),
                        "the Documentation agent", "2026-11-11"),
                "decisions", new DocumentAssembler.SectionProse("Must not appear", List.of("architecture.adrs"), "x", "2026-11-11"));
        DocumentModel m = DocumentAssembler.assemble(t, meta(t), List.of(), data, prose);

        DocumentModel.Section context = m.sections().stream().filter(s -> s.key().equals("context")).findFirst().orElseThrow();
        assertThat(context.blocks()).hasAtLeastOneElementOfType(Prose.class).hasAtLeastOneElementOfType(DocumentModel.Figure.class)
                .hasAtLeastOneElementOfType(DocumentModel.Table.class);
        DocumentModel.Section decisions = m.sections().stream().filter(s -> s.key().equals("decisions")).findFirst().orElseThrow();
        assertThat(decisions.blocks()).noneMatch(b -> b instanceof Prose).hasOnlyElementsOfType(Unavailable.class);
        assertThat(((Unavailable) decisions.blocks().getFirst()).reason()).contains("No architecture decision");
        DocumentModel.Section impl = m.sections().stream().filter(s -> s.key().equals("implementation")).findFirst().orElseThrow();
        assertThat(((DocumentModel.Paragraph) impl.blocks().getFirst()).text()).isEqualTo("Repository: none recorded.");
        // Datasets nobody supplied are gaps too.
        assertThat(m.missingEvidence()).isGreaterThanOrEqualTo(10);
        assertThat(m.figures()).hasSize(1);
        assertThat(m.figures().getFirst().fileBase()).isEqualTo("figure-1");
        assertThat(m.sections().getLast().key()).isEqualTo("evidence");
        assertThat(m.evidence()).containsExactly("architecture:SYSTEM_CONTEXT:v1");
        assertThat(m.references()).extracting(DocumentModel.Reference::dataset).contains("project.overview",
                "architecture.system_context");
        assertThat(m.sections().stream().filter(DocumentModel.Section::appendix).map(DocumentModel.Section::number))
                .containsExactly("Appendix A", "Appendix B");
        assertThat(m.withStatus("FAILED").meta().status()).isEqualTo("FAILED");
        assertThat(m.fields()).containsEntry("documentNumber", "SHOP-SDD-001").containsEntry("baseline", "1");
    }

    @Test
    void recordTextBecomesParagraphs() {
        List<DocumentModel.Paragraph> p = DocumentAssembler.paragraphs("# Title\nline one\nline two\n\n* bullet\n```\nx\n  y\n```\nend");
        assertThat(p).extracting(DocumentModel.Paragraph::style).containsExactly(Style.HEADING, Style.NORMAL, Style.BULLET, Style.CODE,
                Style.NORMAL);
        assertThat(p.get(1).text()).isEqualTo("line one line two");
        assertThat(p.get(3).text()).isEqualTo("x\n  y");
        assertThat(DocumentAssembler.paragraphs(null)).isEmpty();
        assertThat(DocumentAssembler.paragraphs("```\nunclosed")).extracting(DocumentModel.Paragraph::style).containsExactly(Style.CODE);
    }

    @Test
    void datasetVersionsFollowContent() {
        Dataset a = Dataset.table("x", "X", List.of("A"), List.of(List.of("1")), List.of());
        Dataset b = Dataset.table("x", "X", List.of("A"), List.of(List.of("1")), List.of());
        Dataset c = Dataset.table("x", "X", List.of("A"), List.of(List.of("2")), List.of());
        assertThat(a.version()).isEqualTo(b.version()).isNotEqualTo(c.version());
        assertThat(a.withVersion("sha").version()).isEqualTo("sha");
        assertThat(Dataset.unavailable("x", "X", "why").available()).isFalse();
        assertThat(Dataset.text("x", "X", "", List.of()).empty()).isTrue();
    }
}
