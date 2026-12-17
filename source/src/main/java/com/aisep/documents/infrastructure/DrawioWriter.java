package com.aisep.documents.infrastructure;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * Draw.io files for diagrams (FR-DGN-002): an uncompressed {@code mxfile} with one page holding the
 * rendered SVG as an image cell and the diagram's title, so the figure opens and can be annotated in
 * diagrams.net. The PlantUML or Mermaid source stays the editable original and is stored beside it.
 */
@Component
public class DrawioWriter {

    private static final Pattern WIDTH = Pattern.compile("<svg[^>]*?\\swidth=\"([0-9.]+)(px)?\"", Pattern.DOTALL);
    private static final Pattern HEIGHT = Pattern.compile("<svg[^>]*?\\sheight=\"([0-9.]+)(px)?\"", Pattern.DOTALL);
    private static final Pattern VIEWBOX = Pattern.compile("<svg[^>]*?\\sviewBox=\"[-0-9.]+[ ,]+[-0-9.]+[ ,]+([0-9.]+)[ ,]+([0-9.]+)\"",
            Pattern.DOTALL);

    public byte[] write(String title, byte[] svg) {
        String head = new String(svg, 0, Math.min(svg.length, 4096), StandardCharsets.UTF_8);
        double[] size = size(head);
        int w = (int) Math.max(40, Math.min(4000, Math.round(size[0])));
        int h = (int) Math.max(40, Math.min(4000, Math.round(size[1])));
        String data = Base64.getEncoder().encodeToString(svg);
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<mxfile host=\"AI-SEP\" type=\"device\">\n"
                + "  <diagram id=\"aisep-1\" name=\"" + attr(title) + "\">\n"
                + "    <mxGraphModel dx=\"" + (w + 80) + "\" dy=\"" + (h + 120) + "\" grid=\"1\" gridSize=\"10\" guides=\"1\" "
                + "tooltips=\"1\" connect=\"1\" arrows=\"1\" fold=\"1\" page=\"1\" pageScale=\"1\" pageWidth=\"" + (w + 80)
                + "\" pageHeight=\"" + (h + 120) + "\" math=\"0\" shadow=\"0\">\n"
                + "      <root>\n"
                + "        <mxCell id=\"0\"/>\n"
                + "        <mxCell id=\"1\" parent=\"0\"/>\n"
                + "        <mxCell id=\"title\" value=\"" + attr(title) + "\" style=\"text;html=0;align=left;verticalAlign=middle;"
                + "fontStyle=1;fontSize=14;\" vertex=\"1\" parent=\"1\">\n"
                + "          <mxGeometry x=\"40\" y=\"20\" width=\"" + w + "\" height=\"30\" as=\"geometry\"/>\n"
                + "        </mxCell>\n"
                + "        <mxCell id=\"figure\" value=\"\" style=\"shape=image;verticalLabelPosition=bottom;verticalAlign=top;"
                + "imageAspect=0;aspect=fixed;image=data:image/svg+xml," + data + ";\" vertex=\"1\" parent=\"1\">\n"
                + "          <mxGeometry x=\"40\" y=\"60\" width=\"" + w + "\" height=\"" + h + "\" as=\"geometry\"/>\n"
                + "        </mxCell>\n"
                + "      </root>\n"
                + "    </mxGraphModel>\n"
                + "  </diagram>\n"
                + "</mxfile>\n";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    static double[] size(String svgHead) {
        Matcher vb = VIEWBOX.matcher(svgHead);
        Matcher w = WIDTH.matcher(svgHead);
        Matcher h = HEIGHT.matcher(svgHead);
        if (w.find() && h.find()) {
            return new double[] {Double.parseDouble(w.group(1)), Double.parseDouble(h.group(1))};
        }
        if (vb.find()) {
            return new double[] {Double.parseDouble(vb.group(1)), Double.parseDouble(vb.group(2))};
        }
        return new double[] {800, 600};
    }

    private static String attr(String s) {
        return Texts.xmlSafe(s).replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\n", "&#10;");
    }
}
