package com.aisep.documents.application;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.documents.api.DocumentQuery;
import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.shared.Errors;

/** {@link DocumentQuery} over the document store. */
@Component
class DocumentQueryAdapter implements DocumentQuery {

    private final JdbcDocumentStore store;
    private final StalenessDetector staleness;
    private final ArtifactStore artifacts;

    DocumentQueryAdapter(JdbcDocumentStore store, StalenessDetector staleness, ArtifactStore artifacts) {
        this.store = store;
        this.staleness = staleness;
        this.artifacts = artifacts;
    }

    @Override
    @Transactional
    public List<CurrentVersion> current(UUID projectId) {
        staleness.check(projectId);
        Map<UUID, JdbcDocumentStore.DocumentRow> docs = new HashMap<>();
        store.documents(projectId).forEach(d -> docs.put(d.id(), d));
        List<CurrentVersion> out = new ArrayList<>();
        for (JdbcDocumentStore.VersionRow v : store.currentVersions(projectId)) {
            JdbcDocumentStore.DocumentRow d = docs.get(v.documentId());
            if (d != null) {
                out.add(new CurrentVersion(d.documentType(), d.docNumber(), d.id(), v.id(), v.versionNo(), v.status(),
                        v.commitSha(), v.contentHash(), v.missingEvidence(), v.reviewReason()));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<FileInfo> files(UUID versionId) {
        return store.files(versionId).stream().map(f -> new FileInfo(f.format(), f.fileName(), f.sha256(), f.sizeBytes())).toList();
    }

    @Override
    public InputStream open(UUID versionId, String fileName) {
        return store.files(versionId).stream().filter(f -> f.fileName().equals(fileName)).findFirst()
                .map(f -> artifacts.open(f.storagePath())).orElseThrow(() -> new Errors.NotFound("The file"));
    }
}
