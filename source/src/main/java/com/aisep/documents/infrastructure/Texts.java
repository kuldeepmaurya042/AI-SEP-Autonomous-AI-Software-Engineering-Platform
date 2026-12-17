package com.aisep.documents.infrastructure;

import java.util.List;

/** Text helpers shared by the renderers. */
final class Texts {

    private Texts() {}

    /** Removes characters that XML 1.0 cannot carry (OOXML parts are XML). */
    static String xmlSafe(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\t' || c == '\n' || c == '\r' || c >= 0x20 && c != 0xFFFE && c != 0xFFFF) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** A spreadsheet cell that cannot be read as a formula (CSV/formula injection). */
    static String formulaSafe(String value) {
        return !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }

    static String csvCell(String value) {
        return "\"" + formulaSafe(xmlSafe(value)).replace("\"", "\"\"") + "\"";
    }

    static String csv(List<String> columns, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", columns.stream().map(Texts::csvCell).toList())).append("\r\n");
        for (List<String> r : rows) {
            sb.append(String.join(",", r.stream().map(Texts::csvCell).toList())).append("\r\n");
        }
        return sb.toString();
    }

    /** Width and height of a PNG from its IHDR chunk, without decoding the image. */
    static int[] pngSize(byte[] png) {
        if (png.length < 24 || (png[0] & 0xff) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G'
                || png[12] != 'I' || png[13] != 'H' || png[14] != 'D' || png[15] != 'R') {
            throw new IllegalArgumentException("Not a PNG image");
        }
        int w = (png[16] & 0xff) << 24 | (png[17] & 0xff) << 16 | (png[18] & 0xff) << 8 | png[19] & 0xff;
        int h = (png[20] & 0xff) << 24 | (png[21] & 0xff) << 16 | (png[22] & 0xff) << 8 | png[23] & 0xff;
        if (w <= 0 || h <= 0 || w > 30_000 || h > 30_000) {
            throw new IllegalArgumentException("Implausible PNG size");
        }
        return new int[] {w, h};
    }
}
