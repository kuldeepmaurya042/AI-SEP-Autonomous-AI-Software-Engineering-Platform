package com.aisep.project.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.project.api.ProjectDeleted;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * After a hard delete commits, removes the project's files from every storage area: uploaded
 * documents and quarantined files, generated documents, run and security evidence, test assets and
 * release packages (DATA-08, closes OPEN-M10-01). Repositories and working copies are removed by the
 * scm module. AI-SEP keeps no provider-side files or sessions (the Messages API is stateless), so
 * nothing is requested from the provider. The removal is audited; audit records themselves stay.
 */
@Component
class ProjectFilePurger {

    private static final Logger log = LoggerFactory.getLogger(ProjectFilePurger.class);

    private final ArtifactStore artifacts;
    private final AuditRecorder audit;

    ProjectFilePurger(ArtifactStore artifacts, AuditRecorder audit) {
        this.artifacts = artifacts;
        this.audit = audit;
    }

    @ApplicationModuleListener
    void on(ProjectDeleted event) {
        ArtifactStore.PurgeResult result = artifacts.purgeProject(event.projectId());
        log.info("Removed {} files ({} bytes) of deleted project {}", result.files(), result.bytes(), event.key());
        audit.record(AuditEvent.bySystem("PROJECT_FILES_DELETED", event.projectId(),
                Map.of("key", event.key(), "files", result.files(), "bytes", result.bytes(), "trees", result.trees()),
                AuditEvent.Outcome.SUCCESS));
    }
}
