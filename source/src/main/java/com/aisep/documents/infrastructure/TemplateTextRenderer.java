package com.aisep.documents.infrastructure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.exceptions.TemplateEngineException;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.StringTemplateResolver;

import com.aisep.documents.domain.DocumentAssembler;
import com.aisep.documents.domain.DocumentFormat;
import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.domain.DocumentModel.Block;
import com.aisep.documents.domain.DocumentModel.Figure;
import com.aisep.documents.domain.DocumentModel.Paragraph;
import com.aisep.documents.domain.DocumentModel.Prose;
import com.aisep.documents.domain.DocumentModel.Table;
import com.aisep.documents.domain.DocumentModel.Unavailable;

/**
 * Renders Markdown, HTML and plain text from Thymeleaf templates (FR-DGN-004, D-29): TEXT mode for
 * Markdown and text, HTML mode (escaping by default) for HTML. Templates see only plain maps,
 * lists and strings ({@code doc}) and the {@code fmt} helper, never application objects; Thymeleaf
 * 3.1 refuses static class access and object creation in expressions.
 */
@Component
public class TemplateTextRenderer {

    /** Thrown when a template cannot be parsed or rendered. */
    public static final class TemplateFailed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TemplateFailed(String message) {
            super(message);
        }
    }

    private final TemplateEngine text = engine(TemplateMode.TEXT);
    private final TemplateEngine html = engine(TemplateMode.HTML);

    private static TemplateEngine engine(TemplateMode mode) {
        StringTemplateResolver resolver = new StringTemplateResolver();
        resolver.setTemplateMode(mode);
        resolver.setCacheable(false);
        TemplateEngine engine = new TemplateEngine();
        engine.setTemplateResolver(resolver);
        return engine;
    }

    public String render(DocumentFormat format, String template, DocumentModel model) {
        Context ctx = new Context();
        ctx.setVariable("doc", view(model));
        ctx.setVariable("fmt", new Formatter());
        TemplateEngine engine = switch (format) {
            case HTML -> html;
            case MARKDOWN, TEXT -> text;
            default -> throw new IllegalArgumentException(format + " is not a text format");
        };
        try {
            return engine.process(template, ctx);
        } catch (TemplateEngineException e) {
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            String why = root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
            throw new TemplateFailed(why.length() > 300 ? why.substring(0, 300) : why);
        }
    }

    /** The model as nested maps, lists and strings. */
    static Map<String, Object> view(DocumentModel model) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("fields", model.fields());
        doc.put("revisions", model.revisions().stream().map(r -> Map.of("version", String.valueOf(r.version()), "date",
                r.date(), "status", r.status(), "note", r.note())).toList());
        List<Map<String, Object>> sections = new ArrayList<>();
        int tableNo = 0;
        for (DocumentModel.Section s : model.sections()) {
            List<Map<String, Object>> blocks = new ArrayList<>();
            for (Block b : s.blocks()) {
                switch (b) {
                    case Paragraph p -> blocks.add(paragraph(p));
                    case Table t -> {
                        tableNo++;
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("kind", "TABLE");
                        m.put("number", String.valueOf(tableNo));
                        m.put("title", t.title());
                        m.put("columns", t.columns());
                        m.put("rows", t.rows());
                        blocks.add(m);
                    }
                    case Figure f -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("kind", "FIGURE");
                        m.put("number", String.valueOf(f.number()));
                        m.put("title", f.title());
                        m.put("format", f.format());
                        m.put("source", f.source());
                        m.put("file", f.fileBase());
                        blocks.add(m);
                    }
                    case Unavailable u -> blocks.add(Map.of("kind", "UNAVAILABLE", "title", u.title(), "dataset", u.dataset(),
                            "reason", u.reason()));
                    case Prose p -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("kind", "PROSE");
                        m.put("paragraphs", DocumentAssembler.paragraphs(p.text()).stream()
                                .map(TemplateTextRenderer::paragraph).toList());
                        m.put("note", "Narrative written by " + p.author() + " on " + p.writtenAt() + " from: "
                                + String.join(", ", p.sources()));
                        blocks.add(m);
                    }
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("number", s.number());
            m.put("heading", s.number() + (s.appendix() ? ": " : " ") + s.title());
            m.put("title", s.title());
            m.put("appendix", s.appendix());
            m.put("blocks", blocks);
            sections.add(m);
        }
        doc.put("sections", sections);
        doc.put("references", model.references().stream().map(r -> Map.of("id", r.id(), "title", r.title(), "dataset",
                r.dataset(), "version", r.version())).toList());
        doc.put("missingEvidence", String.valueOf(model.missingEvidence()));
        return doc;
    }

    private static Map<String, Object> paragraph(Paragraph p) {
        return Map.of("kind", p.style().name(), "text", p.text());
    }

    /** Helpers for templates: Markdown escaping of table cells and line handling. */
    public static final class Formatter {

        /** A Markdown table cell: pipes escaped, line breaks as {@code <br>}. */
        public String cell(Object value) {
            String s = value == null ? "" : value.toString();
            return s.replace("\\", "\\\\").replace("|", "\\|").replace("\r", "").replace("\n", "<br>");
        }

        /** A Markdown table separator row for {@code n} columns. */
        public String separator(List<?> columns) {
            return "|" + "---|".repeat(Math.max(1, columns.size()));
        }

        /** Text lines indented by four spaces (plain-text code blocks). */
        public String indent(Object value) {
            String s = value == null ? "" : value.toString();
            return "    " + s.replace("\r", "").replace("\n", "\n    ");
        }

        /** A plain-text table row: cells joined with " | ", line breaks flattened. */
        public String row(List<?> cells) {
            List<String> out = new ArrayList<>();
            for (Object c : cells) {
                out.add(c == null ? "" : c.toString().replace("\r", "").replace("\n", " / "));
            }
            return String.join(" | ", out);
        }
    }
}
