package com.aisep.traceability.api;

import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * Trace links and the requirements traceability matrix (DATA-11, FR-TST-012). Derived links are
 * refreshed from the modules' own records on every read; manual links are kept as people added them.
 */
public interface TraceQuery {

    record LinkView(UUID id, String fromType, String fromId, String toType, String toId, String linkType, String origin,
            String label, @Nullable UUID createdBy) {}

    /** One requirement and what it is traced to. */
    record MatrixRow(String requirement, String type, String text, List<String> design, List<String> tasks,
            List<String> commits, List<String> testCases, List<String> results, List<String> defects, List<String> findings,
            List<String> documents) {}

    record Coverage(int requirements, int withDesign, int withTasks, int withCommits, int withTests, int passing,
            int withDocuments, int links) {}

    record Matrix(List<MatrixRow> rows, Coverage coverage, String version) {}

    List<LinkView> links(UUID projectId);

    Matrix matrix(UUID projectId);
}
