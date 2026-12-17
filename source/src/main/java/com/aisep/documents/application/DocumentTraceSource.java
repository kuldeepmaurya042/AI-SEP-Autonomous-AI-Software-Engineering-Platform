package com.aisep.documents.application;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.documents.infrastructure.JdbcDocumentStore.DocumentRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.VersionRow;
import com.aisep.traceability.spi.TraceSource;

import tools.jackson.databind.json.JsonMapper;

/**
 * Trace links of document versions (DATA-11, FR-DGN-007): each current version to the baseline,
 * commit, ADRs, runs and executions it was built from.
 */
@Component
class DocumentTraceSource implements TraceSource {

    private final JdbcDocumentStore store;
    private final JsonMapper json;

    DocumentTraceSource(JdbcDocumentStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    static String id(DocumentRow d, VersionRow v) {
        return d.docNumber() + " v" + v.versionNo();
    }

    private Map<UUID, DocumentRow> documents(UUID projectId) {
        Map<UUID, DocumentRow> out = new HashMap<>();
        store.documents(projectId).forEach(d -> out.put(d.id(), d));
        return out;
    }

    @Override
    public List<Link> links(UUID projectId) {
        Map<UUID, DocumentRow> docs = documents(projectId);
        List<Link> out = new ArrayList<>();
        for (VersionRow v : store.currentVersions(projectId)) {
            DocumentRow d = docs.get(v.documentId());
            if (d == null || "RENDERING".equals(v.status())) {
                continue;
            }
            String id = id(d, v);
            if (v.baselineNo() != null) {
                out.add(new Link("DOCUMENT_VERSION", id, "BASELINE", String.valueOf(v.baselineNo()), "BUILT_ON", "Baseline"));
            }
            if (v.commitSha() != null && !v.commitSha().isBlank()) {
                out.add(new Link("DOCUMENT_VERSION", id, "COMMIT", v.commitSha(), "BUILT_AT", "Commit"));
            }
            json.readTree(v.adrJson()).forEach(a -> out.add(new Link("DOCUMENT_VERSION", id, "ADR", a.asString(), "DESCRIBES", "")));
            json.readTree(v.evidenceJson()).forEach(e -> {
                String s = e.asString("");
                if (s.startsWith("run:")) {
                    out.add(new Link("DOCUMENT_VERSION", id, "RUN", s.substring(4), "CITES", ""));
                } else if (s.startsWith("execution:")) {
                    out.add(new Link("DOCUMENT_VERSION", id, "EXECUTION", s.substring(10), "CITES", ""));
                }
            });
        }
        return out;
    }

    @Override
    public List<Node> nodes(UUID projectId) {
        Map<UUID, DocumentRow> docs = documents(projectId);
        List<Node> out = new ArrayList<>();
        for (VersionRow v : store.currentVersions(projectId)) {
            DocumentRow d = docs.get(v.documentId());
            if (d != null) {
                out.add(new Node("DOCUMENT_VERSION", id(d, v), d.title(), v.status()));
            }
        }
        return out;
    }
}
