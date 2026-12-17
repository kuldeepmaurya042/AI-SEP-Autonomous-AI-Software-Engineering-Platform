package com.aisep.traceability.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.aisep.traceability.api.TraceQuery.Coverage;
import com.aisep.traceability.api.TraceQuery.Matrix;
import com.aisep.traceability.api.TraceQuery.MatrixRow;
import com.aisep.traceability.spi.TraceSource.Link;
import com.aisep.traceability.spi.TraceSource.Node;

/**
 * The requirements traceability matrix computed from links (both directions) and nodes. Indirect
 * links are followed where records do not meet directly: a requirement's commits are the commits
 * made by the jobs of its tasks, its defects include those raised against its test cases, and its
 * documents include versions built on the baseline that holds it.
 */
public final class TraceGraph {

    public static final Set<String> NODE_TYPES = Set.of("REQUIREMENT", "BASELINE", "ADR", "ARCHITECTURE", "TASK", "JOB",
            "COMMIT", "TEST_CASE", "EXECUTION", "RUN", "DEFECT", "FINDING", "DOCUMENT_VERSION", "RELEASE");

    private record Key(String type, String id) {}

    private final Map<Key, Set<Key>> adjacency = new HashMap<>();
    private final Map<Key, Node> nodes = new HashMap<>();
    private final int linkCount;

    public TraceGraph(Collection<Link> links, Collection<Node> nodeList) {
        for (Link l : links) {
            Key a = new Key(l.fromType(), l.fromId());
            Key b = new Key(l.toType(), l.toId());
            adjacency.computeIfAbsent(a, k -> new LinkedHashSet<>()).add(b);
            adjacency.computeIfAbsent(b, k -> new LinkedHashSet<>()).add(a);
        }
        for (Node n : nodeList) {
            nodes.putIfAbsent(new Key(n.type(), n.id()), n);
        }
        this.linkCount = links.size();
    }

    private Set<String> neighbours(Key k, String type) {
        Set<String> out = new TreeSet<>();
        for (Key n : adjacency.getOrDefault(k, Set.of())) {
            if (n.type().equals(type)) {
                out.add(n.id());
            }
        }
        return out;
    }

    private Set<String> neighbours(String fromType, Collection<String> ids, String type) {
        Set<String> out = new TreeSet<>();
        for (String id : ids) {
            out.addAll(neighbours(new Key(fromType, id), type));
        }
        return out;
    }

    private String label(String type, String id) {
        Node n = nodes.get(new Key(type, id));
        return n == null || n.title().isBlank() ? id : id + " " + n.title();
    }

    public Matrix matrix() {
        List<Node> requirements = nodes.values().stream().filter(n -> "REQUIREMENT".equals(n.type()))
                .sorted(java.util.Comparator.comparing(Node::id, TraceGraph::naturalCompare)).toList();
        List<MatrixRow> rows = new ArrayList<>();
        int design = 0;
        int tasked = 0;
        int committed = 0;
        int tested = 0;
        int passing = 0;
        int documented = 0;
        for (Node r : requirements) {
            Key k = new Key("REQUIREMENT", r.id());
            Set<String> adrs = neighbours(k, "ADR");
            Set<String> architecture = neighbours(k, "ARCHITECTURE");
            Set<String> tasks = neighbours(k, "TASK");
            Set<String> jobs = neighbours("TASK", tasks, "JOB");
            Set<String> commits = new TreeSet<>(neighbours("JOB", jobs, "COMMIT"));
            commits.addAll(neighbours(k, "COMMIT"));
            Set<String> cases = neighbours(k, "TEST_CASE");
            Set<String> defects = new TreeSet<>(neighbours(k, "DEFECT"));
            defects.addAll(neighbours("TEST_CASE", cases, "DEFECT"));
            Set<String> findings = neighbours(k, "FINDING");
            Set<String> documents = new TreeSet<>(neighbours(k, "DOCUMENT_VERSION"));
            documents.addAll(neighbours("BASELINE", neighbours(k, "BASELINE"), "DOCUMENT_VERSION"));
            documents.addAll(neighbours("ADR", adrs, "DOCUMENT_VERSION"));
            List<String> results = new ArrayList<>();
            boolean allPass = !cases.isEmpty();
            for (String c : cases) {
                Node n = nodes.get(new Key("TEST_CASE", c));
                String status = n == null || n.status().isBlank() ? "NOT_RUN" : n.status();
                results.add(c + " " + status);
                allPass &= "PASS".equals(status);
            }
            List<String> designList = new ArrayList<>(adrs.stream().map(a -> label("ADR", a)).toList());
            designList.addAll(architecture.stream().map(a -> label("ARCHITECTURE", a)).toList());
            if (!designList.isEmpty()) {
                design++;
            }
            if (!tasks.isEmpty()) {
                tasked++;
            }
            if (!commits.isEmpty()) {
                committed++;
            }
            if (!cases.isEmpty()) {
                tested++;
            }
            if (allPass) {
                passing++;
            }
            if (!documents.isEmpty()) {
                documented++;
            }
            rows.add(new MatrixRow(r.id(), r.status(), r.title(), designList,
                    tasks.stream().map(t -> label("TASK", t)).toList(),
                    commits.stream().map(c -> c.length() > 12 ? c.substring(0, 12) : c).toList(),
                    cases.stream().map(c -> label("TEST_CASE", c)).toList(), results,
                    defects.stream().map(d -> label("DEFECT", d)).toList(),
                    findings.stream().map(f -> label("FINDING", f)).toList(),
                    documents.stream().map(d -> label("DOCUMENT_VERSION", d)).toList()));
        }
        Coverage coverage = new Coverage(requirements.size(), design, tasked, committed, tested, passing, documented, linkCount);
        return new Matrix(rows, coverage, version(rows));
    }

    private static String version(List<MatrixRow> rows) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (MatrixRow r : rows) {
                md.update(r.toString().getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest()).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Orders FR-2 before FR-10. */
    static int naturalCompare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i;
                int sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) {
                    i++;
                }
                while (j < b.length() && Character.isDigit(b.charAt(j))) {
                    j++;
                }
                String na = a.substring(si, i).replaceFirst("^0+(?=.)", "");
                String nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                int c = na.length() != nb.length() ? Integer.compare(na.length(), nb.length()) : na.compareTo(nb);
                if (c != 0) {
                    return c;
                }
            } else {
                if (ca != cb) {
                    return Character.compare(ca, cb);
                }
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
}
