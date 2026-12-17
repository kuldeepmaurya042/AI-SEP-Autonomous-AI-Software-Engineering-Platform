package com.aisep.documents.domain;

/** Output formats of generated documents (FR-DGN-002). */
public enum DocumentFormat {
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PDF("pdf", "application/pdf"),
    MARKDOWN("md", "text/markdown; charset=UTF-8"),
    HTML("html", "text/html; charset=UTF-8"),
    TEXT("txt", "text/plain; charset=UTF-8"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    CSV("csv", "text/csv; charset=UTF-8"),
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    /** Diagram images and sources (one file per diagram). */
    PNG("png", "image/png"),
    SVG("svg", "image/svg+xml"),
    PLANTUML("puml", "text/plain; charset=UTF-8"),
    MERMAID("mmd", "text/plain; charset=UTF-8"),
    DRAWIO("drawio", "application/xml");

    private final String extension;
    private final String contentType;

    DocumentFormat(String extension, String contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    public String extension() {
        return extension;
    }

    public String contentType() {
        return contentType;
    }

    /** True for the per-diagram formats, produced only when the document has diagrams. */
    public boolean diagram() {
        return this == PNG || this == SVG || this == PLANTUML || this == MERMAID || this == DRAWIO;
    }

    /** True for formats produced in the render sandbox (LibreOffice, PlantUML, Mermaid CLI). */
    public boolean sandboxed() {
        return this == PDF || this == PNG || this == SVG || this == DRAWIO;
    }
}
