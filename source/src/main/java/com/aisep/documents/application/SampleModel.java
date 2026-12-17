package com.aisep.documents.application;

import java.util.List;

import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.domain.DocumentModel.Figure;
import com.aisep.documents.domain.DocumentModel.Paragraph;
import com.aisep.documents.domain.DocumentModel.Prose;
import com.aisep.documents.domain.DocumentModel.Style;
import com.aisep.documents.domain.DocumentModel.Table;
import com.aisep.documents.domain.DocumentModel.Unavailable;

/** A model with every block kind, used to validate and preview templates. Its content is labelled as a sample. */
final class SampleModel {

    private SampleModel() {}

    static DocumentModel model() {
        DocumentModel.Metadata meta = new DocumentModel.Metadata("SAMPLE-SRS-001", "Sample document (template preview)", "SRS",
                2, "2026-01-01", "INCOMPLETE", "Documentation", "SAMPLE", "Template preview", "1", "0123456789abcdef");
        return new DocumentModel(meta,
                List.of(new DocumentModel.Revision(1, "2025-12-01", "COMPLETE", "First version"),
                        new DocumentModel.Revision(2, "2026-01-01", "INCOMPLETE", "Sample revision")),
                List.of(new DocumentModel.Section("1", "introduction", "Introduction", false, List.of(
                                Paragraph.of("This is sample content for checking a template. It is not a project document."),
                                new Paragraph("A sub-heading", Style.HEADING),
                                new Paragraph("A bullet point", Style.BULLET),
                                new Paragraph("code line 1\ncode line 2", Style.CODE))),
                        new DocumentModel.Section("2", "tables", "Tables and figures", false, List.of(
                                new Table("Sample table", List.of("Key", "Text | with pipe"),
                                        List.of(List.of("FR-1", "A requirement\nover two lines"), List.of("FR-2", "=not a formula"))),
                                new Figure(1, "sample", "Sample diagram", "PLANTUML", "@startuml\nA -> B\n@enduml", "figure-1"),
                                new Prose("Narrative written from records.", List.of("requirements.baseline"), "Documentation agent",
                                        "2026-01-01"))),
                        new DocumentModel.Section("Appendix A", "gaps", "Gaps", true, List.of(
                                new Unavailable("testing.executions", "Test executions", "No test has been executed.")))),
                List.of(new DocumentModel.Reference("R1", "Approved requirement baseline", "requirements.baseline", "abc")),
                List.of("run:sample"));
    }
}
