package com.aisep.intake.infrastructure;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.springframework.stereotype.Component;

/**
 * Checks that a file's content signature matches its extension (FR-DOC-003). Uses Apache Tika's
 * magic-byte detector only (no parsing, SDD 10.1); Office Open XML and OpenDocument containers are
 * confirmed by listing their ZIP entries without decompressing content; text formats must be valid
 * UTF-8 without NUL bytes.
 */
@Component
public class ContentTypeDetector {

    /** Accepted extensions (FR-DOC-002). */
    public static final Set<String> EXTENSIONS = Set.of("pdf", "docx", "doc", "xlsx", "xls", "csv", "txt", "md", "pptx",
            "ppt", "rtf", "odt", "ods", "png", "jpeg", "jpg", "tiff", "tif");

    private static final Map<String, String> OOXML_PART = Map.of("docx", "word/document.xml", "xlsx", "xl/workbook.xml",
            "pptx", "ppt/presentation.xml");
    private static final Map<String, String> ODF_TYPE = Map.of("odt", "application/vnd.oasis.opendocument.text",
            "ods", "application/vnd.oasis.opendocument.spreadsheet");

    private final MimeTypes mimeTypes = MimeTypes.getDefaultMimeTypes();

    /** The detected media type when it fits the extension; otherwise throws {@link Mismatch}. */
    public String check(Path file, String extension) throws IOException {
        String ext = extension.toLowerCase(java.util.Locale.ROOT);
        if (!EXTENSIONS.contains(ext)) {
            throw new Mismatch("Files of type ." + ext + " are not accepted.");
        }
        MediaType detected;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            detected = mimeTypes.detect(in, new Metadata());
        }
        String type = detected.getBaseType().toString();
        boolean ok = switch (ext) {
            case "pdf" -> type.equals("application/pdf");
            case "png" -> type.equals("image/png");
            case "jpg", "jpeg" -> type.equals("image/jpeg");
            case "tif", "tiff" -> type.equals("image/tiff");
            case "rtf" -> type.equals("application/rtf");
            case "doc", "xls", "ppt" -> type.equals("application/x-tika-msoffice");
            case "docx", "xlsx", "pptx" -> isZip(type) && zipHas(file, "[Content_Types].xml") && zipHas(file, OOXML_PART.get(ext));
            case "odt", "ods" -> isZip(type) && ODF_TYPE.get(ext).equals(zipMimetype(file));
            case "txt", "md", "csv" -> isText(file);
            default -> false;
        };
        if (!ok) {
            throw new Mismatch("The file content does not match the ." + ext + " extension.");
        }
        return switch (ext) {
            case "txt", "csv" -> "text/plain";
            case "md" -> "text/markdown";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "odt", "ods" -> ODF_TYPE.get(ext);
            default -> type;
        };
    }

    private static boolean isZip(String type) {
        return type.equals("application/zip") || type.startsWith("application/x-tika-ooxml");
    }

    private static boolean zipHas(Path file, String entry) {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            return zip.getEntry(entry) != null;
        } catch (IOException e) {
            return false;
        }
    }

    private static String zipMimetype(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry entry = zip.getEntry("mimetype");
            if (entry == null || entry.getSize() > 200) {
                return "";
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return new String(in.readNBytes(200), StandardCharsets.US_ASCII).trim();
            }
        } catch (IOException e) {
            return "";
        }
    }

    private static boolean isText(Path file) throws IOException {
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) {
            head = in.readNBytes(64 * 1024);
        }
        for (byte b : head) {
            if (b == 0) {
                return false;
            }
        }
        int end = head.length;
        // Do not fail on a multi-byte character cut at the sample boundary.
        while (end > 0 && end > head.length - 4 && (head[end - 1] & 0xC0) == 0x80) {
            end--;
        }
        if (end > 0 && (head[end - 1] & 0xC0) == 0xC0) {
            end--;
        }
        try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(head, 0, end));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /** The content does not fit the extension, or the type is not accepted. */
    public static final class Mismatch extends IOException {
        private static final long serialVersionUID = 1L;

        public Mismatch(String message) {
            super(message);
        }
    }
}
