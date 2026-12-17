package com.aisep.defects.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.defects.domain.IssueStatus;
import com.aisep.defects.domain.Severity;
import com.aisep.defects.infrastructure.JdbcDefectStore;
import com.aisep.defects.infrastructure.JdbcDefectStore.DefectRow;
import com.aisep.defects.infrastructure.JdbcDefectStore.LinkRow;
import com.aisep.documents.spi.DocumentSource;
import com.aisep.traceability.spi.TraceSource;

/** Defect records for generated documents and trace links. */
@Component
class DefectDocumentSource implements DocumentSource, TraceSource {

    private static final List<String> COLUMNS = List.of("Defect", "Title", "Severity", "Status", "Source", "Requirements",
            "Test cases", "Fix commit", "Raised", "Updated");
    private static final JdbcDefectStore.Filter ALL = new JdbcDefectStore.Filter(null, null, null, null);

    private final JdbcDefectStore store;

    DefectDocumentSource(JdbcDefectStore store) {
        this.store = store;
    }

    @Override
    public Set<String> datasets() {
        return Set.of("defects.summary", "defects.list", "defects.open");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Dataset> dataset(UUID projectId, String name) {
        List<DefectRow> all = store.defects(projectId, ALL);
        return Optional.ofNullable(switch (name) {
            case "defects.summary" -> summary(all);
            case "defects.list" -> list("defects.list", "Defects", all);
            case "defects.open" -> list("defects.open", "Open defects", all.stream()
                    .filter(d -> IssueStatus.OPEN.contains(IssueStatus.valueOf(d.status()))).toList());
            default -> null;
        });
    }

    private static Dataset summary(List<DefectRow> all) {
        Map<String, int[]> bySeverity = new LinkedHashMap<>();
        for (Severity s : Severity.values()) {
            bySeverity.put(s.name(), new int[2]);
        }
        for (DefectRow d : all) {
            int[] c = bySeverity.computeIfAbsent(d.severity(), k -> new int[2]);
            c[IssueStatus.OPEN.contains(IssueStatus.valueOf(d.status())) ? 0 : 1]++;
        }
        List<List<String>> rows = new ArrayList<>();
        bySeverity.forEach((s, c) -> rows.add(List.of(s, String.valueOf(c[0]), String.valueOf(c[1]))));
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        all.forEach(d -> byStatus.merge(d.status(), 1, Integer::sum));
        String text = all.size() + " defect(s) recorded" + (byStatus.isEmpty() ? "." : ": " + String.join(", ",
                byStatus.entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).toList()) + ".");
        return Dataset.of("defects.summary", "Defects by severity", List.of("Severity", "Open", "Closed or resolved"), rows, text,
                List.of(), List.of());
    }

    private Dataset list(String name, String title, List<DefectRow> defects) {
        List<List<String>> rows = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        for (DefectRow d : defects) {
            List<LinkRow> links = store.links(d.id());
            rows.add(List.of(d.defectKey(), d.title(), d.severity(), d.status(), d.source(), joined(links, "REQUIREMENT"),
                    joined(links, "TEST_CASE"), d.fixCommit() == null ? "" : d.fixCommit(), d.createdAt().toString().substring(0, 10),
                    d.updatedAt().toString().substring(0, 10)));
            evidence.add(d.defectKey());
        }
        return Dataset.table(name, title, COLUMNS, rows, evidence);
    }

    private static String joined(List<LinkRow> links, String type) {
        return String.join(", ", links.stream().filter(l -> type.equals(l.linkType())).map(LinkRow::target).toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<Link> links(UUID projectId) {
        List<Link> out = new ArrayList<>();
        for (DefectRow d : store.defects(projectId, ALL)) {
            for (LinkRow l : store.links(d.id())) {
                out.add(new Link("DEFECT", d.defectKey(), l.linkType(), l.target(), "CONCERNS", l.label()));
            }
            if (d.fixCommit() != null) {
                out.add(new Link("DEFECT", d.defectKey(), "COMMIT", d.fixCommit(), "FIXED_IN", "Fix commit"));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Node> nodes(UUID projectId) {
        return store.defects(projectId, ALL).stream().map(d -> new Node("DEFECT", d.defectKey(), d.title(), d.status())).toList();
    }
}
