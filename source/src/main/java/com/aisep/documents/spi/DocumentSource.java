package com.aisep.documents.spi;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * Records a module supplies to generated documents (SDD 10.2). Each module that owns data offers
 * named datasets built only from its stored records (BR-33); the documents module never reads
 * another module's tables. A dataset that cannot be built because its source records do not exist
 * is returned with an {@code unavailableReason}, which the document shows as "Evidence not
 * available" (FR-DGN-009). An available dataset with no rows is a fact ("none recorded"), not a gap.
 */
public interface DocumentSource {

    /** A diagram source: {@code format} is PLANTUML or MERMAID. */
    record Diagram(String key, String title, String format, String source) {}

    /**
     * One dataset.
     *
     * @param version a value that changes whenever the records behind the dataset change; documents
     *     built on an older version are flagged for review (FR-DGN-008)
     * @param evidence IDs of the records used (run, execution, scan IDs, ADR keys), kept with the
     *     document version (FR-DGN-007)
     */
    record Dataset(String name, String title, List<String> columns, List<List<String>> rows, String text,
            List<Diagram> diagrams, String version, List<String> evidence, @Nullable String unavailableReason) {

        public Dataset {
            columns = List.copyOf(columns);
            rows = rows.stream().map(List::copyOf).toList();
            diagrams = List.copyOf(diagrams);
            evidence = List.copyOf(evidence);
        }

        /** A dataset whose version is the hash of its content. */
        public static Dataset of(String name, String title, List<String> columns, List<List<String>> rows, String text,
                List<Diagram> diagrams, List<String> evidence) {
            return new Dataset(name, title, columns, rows, text, diagrams, hash(columns, rows, text, diagrams), evidence, null);
        }

        public static Dataset table(String name, String title, List<String> columns, List<List<String>> rows,
                List<String> evidence) {
            return of(name, title, columns, rows, "", List.of(), evidence);
        }

        public static Dataset text(String name, String title, String text, List<String> evidence) {
            return of(name, title, List.of(), List.of(), text, List.of(), evidence);
        }

        public static Dataset unavailable(String name, String title, String reason) {
            return new Dataset(name, title, List.of(), List.of(), "", List.of(), "unavailable:" + reason, List.of(), reason);
        }

        public boolean available() {
            return unavailableReason == null;
        }

        public boolean empty() {
            return rows.isEmpty() && text.isBlank() && diagrams.isEmpty();
        }

        /** The same dataset with an explicit version (for example the commit it was read at). */
        public Dataset withVersion(String v) {
            return new Dataset(name, title, columns, rows, text, diagrams, v, evidence, unavailableReason);
        }

        static String hash(List<String> columns, List<List<String>> rows, String text, List<Diagram> diagrams) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                update(md, String.join("\u001f", columns));
                for (List<String> row : rows) {
                    update(md, String.join("\u001f", row));
                }
                update(md, text);
                for (Diagram d : diagrams) {
                    update(md, d.key() + '\u001f' + d.title() + '\u001f' + d.format() + '\u001f' + d.source());
                }
                return HexFormat.of().formatHex(md.digest()).substring(0, 32);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        private static void update(MessageDigest md, String s) {
            md.update(s.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0x1e);
        }
    }

    /** Dataset names this source answers. */
    Set<String> datasets();

    /** Builds a dataset from stored records; empty when this source does not offer {@code name}. */
    Optional<Dataset> dataset(UUID projectId, String name);

    /** The dataset's current version; by default computed from the dataset itself. */
    default String version(UUID projectId, String name) {
        return dataset(projectId, name).map(Dataset::version).orElse("none");
    }

    /**
     * Facts recorded with every document version of the project (FR-DGN-007), for example the
     * approved baseline number ({@code baselineNo}) or the current commit ({@code commitSha}).
     */
    default Map<String, String> context(UUID projectId) {
        return Map.of();
    }
}
