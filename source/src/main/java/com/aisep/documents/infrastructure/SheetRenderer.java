package com.aisep.documents.infrastructure;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import com.aisep.documents.domain.DocumentModel;

/**
 * XLSX (one sheet of document control, one per table, one listing evidence gaps) and CSV (the
 * type's primary table). Cells that a spreadsheet would read as formulas are prefixed with an
 * apostrophe.
 */
@Component
public class SheetRenderer {

    static final int MAX_CELL = 32_000;

    public byte[] xlsx(DocumentModel model) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle bold = wb.createCellStyle();
            Font f = wb.createFont();
            f.setBold(true);
            bold.setFont(f);
            Set<String> names = new HashSet<>();
            DocumentModel.Metadata m = model.meta();
            sheet(wb, bold, names, "Document", List.of("Field", "Value"), List.of(
                    List.of("Document number", m.documentNumber()), List.of("Title", m.title()),
                    List.of("Version", String.valueOf(m.version())), List.of("Status", m.status()),
                    List.of("Owner role", m.ownerRole()), List.of("Date", m.date()),
                    List.of("Project", m.projectName() + " (" + m.projectKey() + ")"),
                    List.of("Requirement baseline", m.baselineNo() == null ? "none" : m.baselineNo()),
                    List.of("Commit", m.commitSha() == null ? "none" : m.commitSha()),
                    List.of("Evidence gaps", String.valueOf(model.missingEvidence()))));
            sheet(wb, bold, names, "Revisions", List.of("Version", "Date", "Status", "Change"), model.revisions().stream()
                    .map(r -> List.of(String.valueOf(r.version()), r.date(), r.status(), r.note())).toList());
            int n = 0;
            for (DocumentModel.Table t : model.tables()) {
                n++;
                sheet(wb, bold, names, n + " " + t.title(), t.columns(), t.rows());
            }
            List<List<String>> gaps = model.sections().stream().flatMap(s -> s.blocks().stream()
                    .filter(DocumentModel.Unavailable.class::isInstance).map(DocumentModel.Unavailable.class::cast)
                    .map(u -> List.of(s.number() + " " + s.title(), u.title(), u.reason()))).toList();
            if (!gaps.isEmpty()) {
                sheet(wb, bold, names, "Evidence gaps", List.of("Section", "Records", "Reason"), gaps);
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The primary table as CSV, or the header only when the dataset has no rows. */
    public byte[] csv(List<String> columns, List<List<String>> rows) {
        return ("﻿" + Texts.csv(columns, rows)).getBytes(StandardCharsets.UTF_8);
    }

    private static void sheet(XSSFWorkbook wb, CellStyle bold, Set<String> names, String title, List<String> columns,
            List<List<String>> rows) {
        Sheet sheet = wb.createSheet(sheetName(title, names));
        Row h = sheet.createRow(0);
        for (int i = 0; i < columns.size(); i++) {
            h.createCell(i).setCellValue(Texts.xmlSafe(columns.get(i)));
            h.getCell(i).setCellStyle(bold);
        }
        for (int r = 0; r < rows.size(); r++) {
            Row row = sheet.createRow(r + 1);
            List<String> cells = rows.get(r);
            for (int i = 0; i < Math.min(cells.size(), columns.size()); i++) {
                String v = Texts.xmlSafe(cells.get(i) == null ? "" : cells.get(i));
                row.createCell(i).setCellValue(Texts.formulaSafe(v.length() > MAX_CELL ? v.substring(0, MAX_CELL) + "…" : v));
            }
        }
        for (int i = 0; i < columns.size(); i++) {
            sheet.setColumnWidth(i, Math.min(80, Math.max(12, maxLength(columns.get(i), rows, i))) * 256);
        }
        sheet.createFreezePane(0, 1);
        if (!columns.isEmpty()) {
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(rows.size(), 1), 0, columns.size() - 1));
        }
    }

    private static int maxLength(String header, List<List<String>> rows, int col) {
        int max = header.length();
        for (int r = 0; r < Math.min(rows.size(), 200); r++) {
            List<String> row = rows.get(r);
            if (col < row.size() && row.get(col) != null) {
                max = Math.max(max, Math.min(row.get(col).length(), 80));
            }
        }
        return max + 2;
    }

    /** A unique sheet name of at most 31 characters without the characters Excel forbids. */
    static String sheetName(String title, Set<String> used) {
        String base = title.replaceAll("[\\\\/?*\\[\\]:']", " ").strip();
        if (base.isEmpty()) {
            base = "Sheet";
        }
        base = base.length() > 28 ? base.substring(0, 28).strip() : base;
        String name = base;
        int i = 2;
        while (!used.add(name.toLowerCase(java.util.Locale.ROOT))) {
            name = base + " " + i++;
        }
        return name;
    }
}
