package com.aisep.requirements.application;

import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.BaselineRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.VersionRow;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Baseline package exports (FR-REQ-030): requirements, an RTM skeleton, and the assumption,
 * constraint, risk and open-issue registers, as CSV, XLSX or Markdown. Assumptions are always
 * labelled as assumptions (FR-REQ-032). Cells that a spreadsheet would read as a formula are
 * prefixed with an apostrophe.
 */
@Component
public class BaselineExporter {

    public record Export(String filename, String contentType, byte[] bytes) {}

    private static final List<String> REQ_HEADER = List.of("Key", "Type", "Priority", "Status", "Requirement",
            "Acceptance criteria", "Sources", "Version");
    private static final List<String> RTM_HEADER = List.of("Requirement", "Architecture / design", "Implementation",
            "Test cases", "Test result", "Defects", "Status");
    private static final List<String> REG_HEADER = List.of("Register", "Key", "Entry", "Source");

    private final JdbcRequirementStore store;
    private final JsonMapper json;

    BaselineExporter(JdbcRequirementStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    private record Content(List<List<String>> requirements, List<List<String>> rtm, List<List<String>> registers) {}

    private Content content(BaselineRow b) {
        List<List<String>> reqs = new ArrayList<>();
        List<List<String>> rtm = new ArrayList<>();
        for (JdbcRequirementStore.BaselineEntry e : store.baselineEntries(b.id())) {
            VersionRow v = e.version();
            String key = e.reqKey();
            reqs.add(List.of(key, v.type(), v.priority(), v.status(), v.text(), v.acceptanceCriteria(), sources(v), "v"
                    + v.versionNo()));
            rtm.add(List.of(key, "", "", "", "", "", "Not started"));
        }
        List<List<String>> regs = new ArrayList<>();
        for (JsonNode r : json.readTree(b.registersJson())) {
            String register = r.path("register").asString();
            String label = "ASSUMPTION".equals(register) ? "ASSUMPTION (not a confirmed requirement)" : register;
            regs.add(List.of(label, r.path("key").asString(), r.path("text").asString(), r.path("source").asString()));
        }
        return new Content(reqs, rtm, regs);
    }

    private String sources(VersionRow v) {
        List<String> parts = new ArrayList<>();
        for (JsonNode s : json.readTree(v.sourceRefsJson())) {
            if (s.has("documentId")) {
                parts.add("document " + s.path("documentId").asString() + " v" + s.path("version").asInt()
                        + (s.has("location") ? " " + s.path("location").asString() : ""));
            } else if (s.has("questionKey")) {
                parts.add("answer to " + s.path("questionKey").asString());
            } else if (s.has("changeRequest")) {
                parts.add(s.path("changeRequest").asString());
            }
        }
        return String.join("; ", parts);
    }

    public Export export(BaselineRow b, String projectKey, String format) {
        Content c = content(b);
        String base = projectKey + "-baseline-" + b.baselineNo();
        return switch (format) {
            case "csv" -> new Export(base + ".csv", "text/csv; charset=UTF-8", csv(c).getBytes(StandardCharsets.UTF_8));
            case "md" -> new Export(base + ".md", "text/markdown; charset=UTF-8",
                    markdown(b, projectKey, c).getBytes(StandardCharsets.UTF_8));
            case "xlsx" -> new Export(base + ".xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx(c));
            default -> throw new com.aisep.shared.Errors.BadRequest("FORMAT_INVALID", "Format is csv, xlsx or md.");
        };
    }

    static String safe(String value) {
        return !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }

    private static String csvCell(String value) {
        String v = safe(value);
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static void csvRows(StringBuilder sb, String section, List<String> header, List<List<String>> rows) {
        sb.append(csvCell(section)).append("\r\n");
        sb.append(String.join(",", header.stream().map(BaselineExporter::csvCell).toList())).append("\r\n");
        for (List<String> r : rows) {
            sb.append(String.join(",", r.stream().map(BaselineExporter::csvCell).toList())).append("\r\n");
        }
        sb.append("\r\n");
    }

    private static String csv(Content c) {
        StringBuilder sb = new StringBuilder();
        csvRows(sb, "Requirements", REQ_HEADER, c.requirements());
        csvRows(sb, "Traceability matrix (skeleton)", RTM_HEADER, c.rtm());
        csvRows(sb, "Registers", REG_HEADER, c.registers());
        return sb.toString();
    }

    private static String md(String value) {
        return value.replace("|", "\\|").replace("\r", "").replace("\n", "<br>").replace("<", "&lt;")
                .replace("&lt;br>", "<br>");
    }

    private static void mdTable(StringBuilder sb, List<String> header, List<List<String>> rows) {
        sb.append("| ").append(String.join(" | ", header)).append(" |\n");
        sb.append("|").append(" --- |".repeat(header.size())).append('\n');
        for (List<String> r : rows) {
            sb.append("| ").append(String.join(" | ", r.stream().map(BaselineExporter::md).toList())).append(" |\n");
        }
        sb.append('\n');
    }

    private static String markdown(BaselineRow b, String projectKey, Content c) {
        StringBuilder sb = new StringBuilder("# Requirement baseline ").append(b.baselineNo()).append(" — ")
                .append(projectKey).append("\n\n");
        sb.append("Status: ").append(b.status()).append(" · Created: ").append(b.createdAt()).append(" · SHA-256: `")
                .append(b.contentHash()).append("`\n\n");
        if (!b.summary().isBlank()) {
            sb.append(md(b.summary())).append("\n\n");
        }
        sb.append("## Requirements\n\n");
        mdTable(sb, REQ_HEADER, c.requirements());
        sb.append("## Traceability matrix (skeleton)\n\n");
        mdTable(sb, RTM_HEADER, c.rtm());
        for (Map.Entry<String, String> reg : Map.of("ASSUMPTION", "Assumptions (not confirmed requirements)", "CONSTRAINT",
                "Constraints", "RISK", "Risks", "OPEN_ISSUE", "Open issues").entrySet().stream()
                .sorted(Map.Entry.comparingByKey()).toList()) {
            List<List<String>> rows = c.registers().stream().filter(r -> r.getFirst().startsWith(reg.getKey()))
                    .map(r -> List.of(r.get(1), r.get(2), r.get(3))).toList();
            sb.append("## ").append(reg.getValue()).append("\n\n");
            if (rows.isEmpty()) {
                sb.append("None.\n\n");
            } else {
                mdTable(sb, List.of("Key", "Entry", "Source"), rows);
            }
        }
        return sb.toString();
    }

    private static void sheet(XSSFWorkbook wb, CellStyle bold, String name, List<String> header, List<List<String>> rows) {
        Sheet sheet = wb.createSheet(name);
        Row h = sheet.createRow(0);
        for (int i = 0; i < header.size(); i++) {
            h.createCell(i).setCellValue(header.get(i));
            h.getCell(i).setCellStyle(bold);
        }
        for (int r = 0; r < rows.size(); r++) {
            Row row = sheet.createRow(r + 1);
            for (int i = 0; i < rows.get(r).size(); i++) {
                row.createCell(i).setCellValue(safe(rows.get(r).get(i)));
            }
        }
        for (int i = 0; i < header.size(); i++) {
            sheet.setColumnWidth(i, Math.min(255, i == 4 || i == 2 ? 80 : 20) * 256);
        }
        sheet.createFreezePane(0, 1);
    }

    private static byte[] xlsx(Content c) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle bold = wb.createCellStyle();
            Font f = wb.createFont();
            f.setBold(true);
            bold.setFont(f);
            sheet(wb, bold, "Requirements", REQ_HEADER, c.requirements());
            sheet(wb, bold, "RTM", RTM_HEADER, c.rtm());
            sheet(wb, bold, "Registers", REG_HEADER, c.registers());
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
