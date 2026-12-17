package com.aisep.documents.infrastructure;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.xslf.usermodel.SlideLayout;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFSlideLayout;
import org.apache.poi.xslf.usermodel.XSLFSlideMaster;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.springframework.stereotype.Component;

import com.aisep.documents.domain.DocumentAssembler;
import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.domain.DocumentModel.Block;

/**
 * PPTX for the summary types (FR-DGN-002 "PPTX where a type defines it"): a title slide, one slide
 * per section with its key content as bullets (tables shortened to their first rows), figures as
 * pictures, and a closing slide with the evidence gaps.
 */
@Component
public class SlideRenderer {

    static final int MAX_BULLETS = 9;
    static final int MAX_TABLE_ROWS = 6;
    static final int MAX_TEXT = 220;

    public byte[] pptx(DocumentModel model, Map<String, byte[]> images) {
        try (XMLSlideShow ppt = new XMLSlideShow(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSLFSlideMaster master = ppt.getSlideMasters().getFirst();
            XSLFSlideLayout titleLayout = master.getLayout(SlideLayout.TITLE);
            XSLFSlideLayout contentLayout = master.getLayout(SlideLayout.TITLE_AND_CONTENT);
            XSLFSlideLayout titleOnly = master.getLayout(SlideLayout.TITLE_ONLY);
            DocumentModel.Metadata m = model.meta();
            XSLFSlide first = ppt.createSlide(titleLayout);
            first.getPlaceholder(0).setText(Texts.xmlSafe(m.title()));
            first.getPlaceholder(1).setText(Texts.xmlSafe(m.projectName() + " — " + m.documentNumber() + " v" + m.version()
                    + "\n" + m.status() + " — " + m.date()));
            for (DocumentModel.Section s : model.sections()) {
                if ("introduction".equals(s.key()) || "evidence".equals(s.key())) {
                    continue;
                }
                List<String> bullets = bullets(s);
                XSLFSlide slide = ppt.createSlide(contentLayout);
                slide.getPlaceholder(0).setText(Texts.xmlSafe(s.number() + " " + s.title()));
                XSLFTextShape body = slide.getPlaceholder(1);
                body.clearText();
                for (String b : bullets.isEmpty() ? List.of("No content recorded.") : bullets) {
                    XSLFTextParagraph p = body.addNewTextParagraph();
                    p.addNewTextRun().setText(Texts.xmlSafe(b));
                }
                for (Block b : s.blocks()) {
                    if (b instanceof DocumentModel.Figure f && images.containsKey(f.fileBase())) {
                        picture(ppt, titleOnly, f, images.get(f.fileBase()));
                    }
                }
            }
            XSLFSlide last = ppt.createSlide(contentLayout);
            last.getPlaceholder(0).setText("Evidence");
            XSLFTextShape body = last.getPlaceholder(1);
            body.clearText();
            body.addNewTextParagraph().addNewTextRun().setText(model.missingEvidence() == 0
                    ? "Every section is backed by stored records."
                    : model.missingEvidence() + " section part(s) are marked \"Evidence not available\".");
            body.addNewTextParagraph().addNewTextRun().setText(model.references().size() + " record set(s) and "
                    + model.evidence().size() + " record(s) referenced; see the full document.");
            ppt.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void picture(XMLSlideShow ppt, XSLFSlideLayout layout, DocumentModel.Figure f, byte[] png) throws IOException {
        int[] size;
        try {
            size = Texts.pngSize(png);
        } catch (IllegalArgumentException e) {
            return;
        }
        XSLFSlide slide = ppt.createSlide(layout);
        slide.getPlaceholder(0).setText(Texts.xmlSafe("Figure " + f.number() + ": " + f.title()));
        XSLFPictureData data = ppt.addPicture(new ByteArrayInputStream(png), PictureData.PictureType.PNG);
        java.awt.Dimension page = ppt.getPageSize();
        double maxW = page.getWidth() * 0.9;
        double maxH = page.getHeight() * 0.7;
        double scale = Math.min(1.0, Math.min(maxW / size[0], maxH / size[1]));
        double w = size[0] * scale;
        double h = size[1] * scale;
        slide.createPicture(data).setAnchor(new java.awt.geom.Rectangle2D.Double((page.getWidth() - w) / 2,
                page.getHeight() * 0.22, w, h));
    }

    static List<String> bullets(DocumentModel.Section s) {
        List<String> out = new ArrayList<>();
        for (Block b : s.blocks()) {
            if (out.size() >= MAX_BULLETS) {
                break;
            }
            switch (b) {
                case DocumentModel.Paragraph p -> {
                    if (p.style() != DocumentModel.Style.CODE) {
                        out.add(shorten(p.text()));
                    }
                }
                case DocumentModel.Prose p -> {
                    for (DocumentModel.Paragraph para : DocumentAssembler.paragraphs(p.text())) {
                        if (out.size() < MAX_BULLETS && para.style() != DocumentModel.Style.CODE) {
                            out.add(shorten(para.text()));
                        }
                    }
                }
                case DocumentModel.Table t -> {
                    out.add(t.title() + ": " + t.rows().size() + " entr" + (t.rows().size() == 1 ? "y" : "ies"));
                    for (int i = 0; i < Math.min(MAX_TABLE_ROWS, t.rows().size()) && out.size() < MAX_BULLETS; i++) {
                        List<String> row = t.rows().get(i);
                        out.add("   " + shorten(String.join(" — ", row.subList(0, Math.min(4, row.size())))));
                    }
                }
                case DocumentModel.Unavailable u -> out.add("Evidence not available — " + shorten(u.reason()));
                case DocumentModel.Figure f -> out.add("Figure " + f.number() + ": " + f.title());
            }
        }
        return out;
    }

    private static String shorten(String s) {
        String flat = s.replace("\r", "").replace('\n', ' ').strip();
        return flat.length() > MAX_TEXT ? flat.substring(0, MAX_TEXT) + "…" : flat;
    }
}
