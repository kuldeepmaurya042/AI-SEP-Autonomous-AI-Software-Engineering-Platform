package com.aisep.documents.application;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.aisep.approval.spi.ArtifactHashSource;
import com.aisep.documents.infrastructure.JdbcDocumentStore;

/**
 * The hash a deliverable approval is bound to (FR-DGN-011, FR-APR-007): the current version's
 * content hash while it is complete and current. A version flagged for review, or in any other
 * state, answers a different hash, so a pending decision is refused as changed.
 */
@Component
class DocumentHashSource implements ArtifactHashSource {

    private final JdbcDocumentStore store;

    DocumentHashSource(JdbcDocumentStore store) {
        this.store = store;
    }

    @Override
    public String artifactType() {
        return DocumentService.ARTIFACT_TYPE;
    }

    @Override
    public Optional<String> currentHash(UUID projectId, String artifactId) {
        UUID id;
        try {
            id = UUID.fromString(artifactId);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return store.document(id).filter(d -> d.projectId().equals(projectId))
                .flatMap(d -> store.version(d.id(), d.currentVersion()))
                .map(v -> Set.of("COMPLETE", "PENDING_APPROVAL", "APPROVED").contains(v.status()) ? v.contentHash()
                        : DocumentGenerator.sha256Hex(v.contentHash() + ":" + v.status()));
    }
}
