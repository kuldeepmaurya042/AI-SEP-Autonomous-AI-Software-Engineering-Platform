package com.aisep.traceability.spi;

import java.util.List;
import java.util.UUID;

/**
 * Trace links a module derives from its own records (DATA-11): requirement ↔ ADR ↔ task ↔ commit ↔
 * test case ↔ execution ↔ defect/finding ↔ document version ↔ release. Node types are upper-case
 * words ({@code REQUIREMENT}, {@code ADR}, {@code TASK}, {@code JOB}, {@code COMMIT},
 * {@code TEST_CASE}, {@code EXECUTION}, {@code DEFECT}, {@code FINDING}, {@code DOCUMENT_VERSION});
 * IDs are the records' business keys where they have one. Modules that do not share a record join
 * through a common node: a task and a commit are linked through the {@code JOB} that made both.
 */
public interface TraceSource {

    record Link(String fromType, String fromId, String toType, String toId, String linkType, String label) {}

    /** A traced record, so the matrix can show items without links (for example an untested requirement). */
    record Node(String type, String id, String title, String status) {}

    List<Link> links(UUID projectId);

    default List<Node> nodes(UUID projectId) {
        return List.of();
    }
}
