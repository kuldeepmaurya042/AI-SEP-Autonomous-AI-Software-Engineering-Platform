package com.aisep.defects.application;

import com.aisep.defects.infrastructure.JdbcDefectStore;
import com.aisep.defects.infrastructure.JdbcDefectStore.DefectRow;
import com.aisep.defects.infrastructure.JdbcDefectStore.Filter;
import com.aisep.defects.infrastructure.JdbcDefectStore.LinkRow;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.shared.Errors;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Defect register export (FR-DEF-007) as CSV or XLSX, with the same filters as the list. Cells that a
 * spreadsheet would read as a formula are prefixed with an apostrophe.
 */
@Component
public class DefectExporter {

    public record Export(String filename, String contentType, byte[] bytes) {}

    static final List<String> HEADER = List.of("Key", "Title", "Severity", "Status", "Source", "Assignee", "Requirements",
            "Test cases", "Fix commit", "Steps to reproduce", "Expected", "Actual", "Environment", "Created", "Updated");

    private final JdbcDefectStore store;
    private final UserAccounts users;

    DefectExporter(JdbcDefectStore store, UserAccounts users) {
        this.store = store;
        this.users = users;
    }

    @Transactional(readOnly = true)
    public Export export(UUID projectId, String projectKey, Filter filter, String format) {
        List<DefectRow> defects = store.defects(projectId, filter);
        Set<UUID> ids = new HashSet<>();
        defects.stream().map(DefectRow::assigneeId).filter(Objects::nonNull).forEach(ids::add);
        Map<UUID, UserSummary> names = users.findAll(ids);
        List<List<String>> rows = new ArrayList<>();
        for (DefectRow d : defects) {
            List<LinkRow> links = store.links(d.id());
            rows.add(List.of(d.defectKey(), d.title(), d.severity(), d.status(), d.source(),
                    d.assigneeId() == null ? "" : names.containsKey(d.assigneeId()) ? names.get(d.assigneeId()).username()
                            : d.assigneeId().toString(),
                    joined(links, "REQUIREMENT"), joined(links, "TEST_CASE"), d.fixCommit() == null ? "" : d.fixCommit(),
                    d.stepsToReproduce(), d.expected(), d.actual(), d.environment(), d.createdAt().toString(),
                    d.updatedAt().toString()));
        }
        String base = projectKey + "-defects";
        return switch (format == null ? "" : format) {
            case "csv" -> new Export(base + ".csv", "text/csv; charset=UTF-8", csv(rows).getBytes(StandardCharsets.UTF_8));
            case "xlsx" -> new Export(base + ".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    xlsx(rows));
            default -> throw new Errors.BadRequest("FORMAT_INVALID", "Format is csv or xlsx.");
        };
    }

    private static String joined(List<LinkRow> links, String type) {
        return links.stream().filter(l -> type.equals(l.linkType())).map(LinkRow::target).collect(Collectors.joining(", "));
    }

    static String safe(String value) {
        return !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }

    private static String cell(String value) {
        return "\"" + safe(value).replace("\"", "\"\"") + "\"";
    }

    static String csv(List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", HEADER.stream().map(DefectExporter::cell).toList())).append("\r\n");
        for (List<String> r : rows) {
            sb.append(String.join(",", r.stream().map(DefectExporter::cell).toList())).append("\r\n");
        }
        return sb.toString();
    }

    private static byte[] xlsx(List<List<String>> rows) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle bold = wb.createCellStyle();
            Font f = wb.createFont();
            f.setBold(true);
            bold.setFont(f);
            Sheet sheet = wb.createSheet("Defects");
            Row h = sheet.createRow(0);
            for (int i = 0; i < HEADER.size(); i++) {
                h.createCell(i).setCellValue(HEADER.get(i));
                h.getCell(i).setCellStyle(bold);
            }
            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r + 1);
                for (int i = 0; i < rows.get(r).size(); i++) {
                    String v = rows.get(r).get(i);
                    row.createCell(i).setCellValue(safe(v.length() > 32_000 ? v.substring(0, 32_000) + "…" : v));
                }
            }
            for (int i = 0; i < HEADER.size(); i++) {
                sheet.setColumnWidth(i, (i == 1 || i >= 9 && i <= 11 ? 60 : 18) * 256);
            }
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0, rows.size(), 0, HEADER.size() - 1));
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
