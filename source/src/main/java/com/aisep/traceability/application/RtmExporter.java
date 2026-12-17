package com.aisep.traceability.application;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import com.aisep.traceability.api.TraceQuery.Matrix;
import com.aisep.traceability.api.TraceQuery.MatrixRow;

/** RTM export as CSV or XLSX (SDD 13.3 Traceability row). Formula-like cells are prefixed with an apostrophe. */
@Component
public class RtmExporter {

    public static final List<String> HEADER = List.of("Requirement", "Type", "Text", "Design", "Tasks", "Commits",
            "Test cases", "Latest results", "Defects", "Findings", "Documents");

    public static List<List<String>> rows(Matrix m) {
        List<List<String>> out = new ArrayList<>();
        for (MatrixRow r : m.rows()) {
            out.add(List.of(r.requirement(), r.type(), r.text(), String.join("; ", r.design()), String.join("; ", r.tasks()),
                    String.join("; ", r.commits()), String.join("; ", r.testCases()), String.join("; ", r.results()),
                    String.join("; ", r.defects()), String.join("; ", r.findings()), String.join("; ", r.documents())));
        }
        return out;
    }

    static String safe(String v) {
        return !v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0 ? "'" + v : v;
    }

    public byte[] csv(Matrix m) {
        StringBuilder sb = new StringBuilder("﻿");
        List<List<String>> all = new ArrayList<>();
        all.add(HEADER);
        all.addAll(rows(m));
        for (List<String> r : all) {
            sb.append(String.join(",", r.stream().map(c -> "\"" + safe(c).replace("\"", "\"\"") + "\"").toList())).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public byte[] xlsx(Matrix m) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle bold = wb.createCellStyle();
            Font f = wb.createFont();
            f.setBold(true);
            bold.setFont(f);
            Sheet sheet = wb.createSheet("RTM");
            Row h = sheet.createRow(0);
            for (int i = 0; i < HEADER.size(); i++) {
                h.createCell(i).setCellValue(HEADER.get(i));
                h.getCell(i).setCellStyle(bold);
            }
            List<List<String>> rows = rows(m);
            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r + 1);
                for (int i = 0; i < HEADER.size(); i++) {
                    String v = rows.get(r).get(i);
                    row.createCell(i).setCellValue(safe(v.length() > 32_000 ? v.substring(0, 32_000) + "…" : v));
                }
            }
            for (int i = 0; i < HEADER.size(); i++) {
                sheet.setColumnWidth(i, (i == 2 ? 60 : 24) * 256);
            }
            sheet.createFreezePane(1, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(1, rows.size()), 0, HEADER.size() - 1));
            Sheet cov = wb.createSheet("Coverage");
            var c = m.coverage();
            Object[][] lines = {{"Requirements", c.requirements()}, {"With design", c.withDesign()}, {"With tasks", c.withTasks()},
                {"With commits", c.withCommits()}, {"With test cases", c.withTests()}, {"All tests passing", c.passing()},
                {"With documents", c.withDocuments()}, {"Trace links", c.links()}};
            for (int i = 0; i < lines.length; i++) {
                Row row = cov.createRow(i);
                row.createCell(0).setCellValue((String) lines[i][0]);
                row.createCell(1).setCellValue((Integer) lines[i][1]);
            }
            cov.setColumnWidth(0, 24 * 256);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
