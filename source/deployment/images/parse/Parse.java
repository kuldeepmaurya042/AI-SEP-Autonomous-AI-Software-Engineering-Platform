// AI-SEP document parser. Runs only inside the aisep/parse sandbox (SDD 10.1, ADR-10), never in the
// application. Usage: java -cp '/opt/tika/lib/*' Parse.java <input> <extension> <output.json> [minConfidence]
// Writes {"status", "detail", "fragments": [{seq, kind, content, ref, confidence?, lowConfidence?, partial?}]}.
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ocr.TesseractOCRConfig;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

public class Parse {

    record Fragment(String kind, String content, Map<String, Object> ref, Double confidence, boolean lowConfidence, boolean partial) {}

    static final int MAX_FRAGMENT = 8000;
    static final Set<String> IMAGES = Set.of("png", "jpg", "jpeg", "tif", "tiff");
    static final Set<String> SHEETS = Set.of("xlsx", "xls", "ods", "csv");
    static final Set<String> SLIDES = Set.of("pptx", "ppt");

    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]);
        String ext = args[1].toLowerCase(Locale.ROOT);
        Path output = Path.of(args[2]);
        double minConfidence = args.length > 3 ? Double.parseDouble(args[3]) : 60;
        List<Fragment> fragments = new ArrayList<>();
        String status = "OK";
        String detail = "";
        try {
            if (IMAGES.contains(ext)) {
                fragments.addAll(ocr(input, minConfidence, null));
            } else {
                Handler handler = new Handler(ext);
                try {
                    parse(input, handler);
                } catch (EncryptedDocumentException e) {
                    status = "ENCRYPTED";
                    detail = "The file is encrypted or password-protected.";
                } catch (TikaException | org.xml.sax.SAXException | IOException e) {
                    handler.flushAll();
                    if (handler.fragments.isEmpty()) {
                        status = "CORRUPT";
                        detail = "The file could not be read: " + clean(e.getMessage());
                    } else {
                        status = "PARTIAL";
                        detail = "Only part of the file could be read: " + clean(e.getMessage());
                    }
                }
                handler.flushAll();
                fragments.addAll(handler.fragments);
                if ("pdf".equals(ext) && !"ENCRYPTED".equals(status)) {
                    fragments.addAll(ocrScannedPages(input, handler, minConfidence));
                }
                if ("PARTIAL".equals(status)) {
                    List<Fragment> marked = new ArrayList<>();
                    for (Fragment f : fragments) {
                        marked.add(new Fragment(f.kind(), f.content(), f.ref(), f.confidence(), f.lowConfidence(), true));
                    }
                    fragments = marked;
                }
            }
            if (fragments.isEmpty() && "OK".equals(status)) {
                status = "EMPTY";
                detail = "No text was found.";
            }
        } catch (RuntimeException e) {
            status = "CORRUPT";
            detail = "The file could not be read: " + clean(e.getMessage());
        }
        Files.writeString(output, json(status, detail, fragments), StandardCharsets.UTF_8);
    }

    static void parse(Path input, Handler handler) throws Exception {
        AutoDetectParser parser = new AutoDetectParser();
        ParseContext context = new ParseContext();
        TesseractOCRConfig ocrConfig = new TesseractOCRConfig();
        ocrConfig.setSkipOcr(true); // OCR runs separately with per-page confidence
        context.set(TesseractOCRConfig.class, ocrConfig);
        PDFParserConfig pdf = new PDFParserConfig();
        pdf.setExtractInlineImages(false);
        context.set(PDFParserConfig.class, pdf);
        context.set(Parser.class, parser);
        try (InputStream in = Files.newInputStream(input)) {
            parser.parse(in, handler, new Metadata(), context);
        }
    }

    /** Splits Tika's XHTML into fragments per page, sheet or slide, with tables kept separately. */
    static final class Handler extends DefaultHandler {
        final String ext;
        final List<Fragment> fragments = new ArrayList<>();
        final Map<Integer, Integer> charsPerPage = new HashMap<>();
        int container;
        String sheetName;
        int tableIndex;
        boolean inTable;
        boolean inHeading;
        int inHead;
        StringBuilder text = new StringBuilder();
        StringBuilder cell = new StringBuilder();
        List<String> row = new ArrayList<>();
        List<List<String>> table = new ArrayList<>();
        StringBuilder heading = new StringBuilder();

        Handler(String ext) {
            this.ext = ext;
        }

        Map<String, Object> ref() {
            Map<String, Object> ref = new LinkedHashMap<>();
            if (SHEETS.contains(ext)) {
                ref.put("sheet", sheetName != null ? sheetName : "Sheet " + Math.max(container, 1));
            } else if (SLIDES.contains(ext)) {
                ref.put("slide", Math.max(container, 1));
            } else if ("pdf".equals(ext)) {
                ref.put("page", Math.max(container, 1));
            }
            return ref;
        }

        @Override
        public void startElement(String uri, String local, String qName, Attributes atts) {
            String name = local.isEmpty() ? qName : local;
            String cls = atts.getValue("class");
            if ("head".equals(name)) {
                inHead++;
                return;
            }
            if ("div".equals(name) && cls != null && (cls.equals("page") || cls.equals("slide-content"))) {
                flushText();
                container++;
                sheetName = null;
                tableIndex = 0;
            } else if ("table".equals(name)) {
                flushText();
                inTable = true;
                table = new ArrayList<>();
                tableIndex++;
            } else if ("tr".equals(name)) {
                row = new ArrayList<>();
            } else if ("td".equals(name) || "th".equals(name)) {
                cell = new StringBuilder();
            } else if ("h1".equals(name) && SHEETS.contains(ext)) {
                flushText();
                tableIndex = 0;
                inHeading = true;
                heading = new StringBuilder();
            } else if (Set.of("p", "br", "li", "h1", "h2", "h3", "h4", "h5", "h6").contains(name) && !inTable) {
                text.append('\n');
            }
        }

        @Override
        public void endElement(String uri, String local, String qName) {
            String name = local.isEmpty() ? qName : local;
            if ("head".equals(name)) {
                inHead--;
                return;
            }
            if ("td".equals(name) || "th".equals(name)) {
                row.add(cell.toString().trim().replaceAll("\\s+", " "));
            } else if ("tr".equals(name)) {
                if (row.stream().anyMatch(c -> !c.isEmpty())) {
                    table.add(row);
                }
            } else if ("table".equals(name)) {
                inTable = false;
                if (!table.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (List<String> r : table) {
                        sb.append(String.join(" | ", r)).append('\n');
                    }
                    Map<String, Object> ref = ref();
                    ref.put("table", tableIndex);
                    add("TABLE", sb.toString().trim(), ref);
                }
            } else if ("h1".equals(name) && inHeading) {
                inHeading = false;
                sheetName = heading.toString().trim();
            } else if ("div".equals(name)) {
                // page text is flushed when the next page starts or at the end
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (inHead > 0) {
                return;
            }
            if (inHeading) {
                heading.append(ch, start, length);
            } else if (inTable) {
                cell.append(ch, start, length);
            } else {
                text.append(ch, start, length);
            }
            int nonSpace = 0;
            for (int i = start; i < start + length; i++) {
                if (!Character.isWhitespace(ch[i])) {
                    nonSpace++;
                }
            }
            charsPerPage.merge(Math.max(container, 1), nonSpace, Integer::sum);
        }

        void flushText() {
            String t = text.toString().replaceAll("[ \\t]+", " ").replaceAll("\\n\\s*\\n+", "\n\n").trim();
            text = new StringBuilder();
            for (int i = 0; i < t.length(); i += MAX_FRAGMENT) {
                add("TEXT", t.substring(i, Math.min(t.length(), i + MAX_FRAGMENT)), ref());
            }
        }

        void flushAll() {
            flushText();
        }

        void add(String kind, String content, Map<String, Object> ref) {
            if (!content.isBlank()) {
                fragments.add(new Fragment(kind, content, ref, null, false, false));
            }
        }
    }

    /** OCR for PDF pages that carry (almost) no text layer: scanned pages. */
    static List<Fragment> ocrScannedPages(Path pdf, Handler handler, double minConfidence) throws Exception {
        List<Fragment> result = new ArrayList<>();
        int pages = Math.max(handler.container, 1);
        for (int page = 1; page <= pages; page++) {
            if (handler.charsPerPage.getOrDefault(page, 0) >= 20) {
                continue;
            }
            Path dir = Files.createTempDirectory("page");
            Process p = new ProcessBuilder("pdftoppm", "-f", "" + page, "-l", "" + page, "-r", "300", "-png", pdf.toString(),
                    dir.resolve("p").toString()).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (p.waitFor() != 0) {
                continue;
            }
            try (var files = Files.list(dir)) {
                for (Path image : files.toList()) {
                    result.addAll(ocr(image, minConfidence, page));
                }
            }
        }
        return result;
    }

    /** Tesseract with TSV output: text per page and the mean word confidence. */
    static List<Fragment> ocr(Path image, double minConfidence, Integer pdfPage) throws Exception {
        Process p = new ProcessBuilder("tesseract", image.toString(), "stdout", "tsv").redirectError(ProcessBuilder.Redirect.DISCARD).start();
        List<String> lines = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        if (p.waitFor() != 0) {
            throw new IllegalStateException("OCR failed");
        }
        Map<Integer, StringBuilder> text = new TreeMap<>();
        Map<Integer, double[]> conf = new HashMap<>();
        Map<String, Integer> lastLine = new HashMap<>();
        for (String line : lines.subList(Math.min(1, lines.size()), lines.size())) {
            String[] c = line.split("\t", -1);
            if (c.length < 12 || !"5".equals(c[0])) {
                continue;
            }
            int page = Integer.parseInt(c[1]);
            String word = c[11].trim();
            double wc = Double.parseDouble(c[10]);
            if (word.isEmpty() || wc < 0) {
                continue;
            }
            String lineKey = page + "/" + c[2] + "/" + c[3] + "/" + c[4];
            StringBuilder sb = text.computeIfAbsent(page, k -> new StringBuilder());
            Integer previous = lastLine.put("p" + page, lineKey.hashCode());
            if (previous != null && previous != lineKey.hashCode()) {
                sb.append('\n');
            } else if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(word);
            double[] acc = conf.computeIfAbsent(page, k -> new double[2]);
            acc[0] += wc;
            acc[1]++;
        }
        List<Fragment> result = new ArrayList<>();
        for (var e : text.entrySet()) {
            double[] acc = conf.get(e.getKey());
            double mean = Math.round(acc[0] / acc[1] * 10) / 10.0;
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("page", pdfPage != null ? pdfPage : e.getKey());
            result.add(new Fragment("OCR", e.getValue().toString(), ref, mean, mean < minConfidence, false));
        }
        return result;
    }

    static String clean(String s) {
        return s == null ? "unknown error" : s.replaceAll("\\s+", " ").substring(0, Math.min(300, s.replaceAll("\\s+", " ").length()));
    }

    static String json(String status, String detail, List<Fragment> fragments) {
        StringBuilder sb = new StringBuilder("{\"status\":").append(q(status)).append(",\"detail\":").append(q(detail)).append(",\"fragments\":[");
        for (int i = 0; i < fragments.size(); i++) {
            Fragment f = fragments.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"seq\":").append(i + 1).append(",\"kind\":").append(q(f.kind())).append(",\"content\":").append(q(f.content()))
                    .append(",\"ref\":{");
            int j = 0;
            for (var e : f.ref().entrySet()) {
                if (j++ > 0) {
                    sb.append(',');
                }
                sb.append(q(e.getKey())).append(':').append(e.getValue() instanceof Number ? e.getValue().toString() : q(e.getValue().toString()));
            }
            sb.append('}');
            if (f.confidence() != null) {
                sb.append(",\"confidence\":").append(f.confidence()).append(",\"lowConfidence\":").append(f.lowConfidence());
            }
            sb.append(",\"partial\":").append(f.partial()).append('}');
        }
        return sb.append("]}").toString();
    }

    static String q(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
