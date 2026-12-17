package com.aisep.scm.application;

import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.project.api.ProjectDeleted;
import com.aisep.scm.domain.ScmErrors;
import com.aisep.shared.AisepException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The repository sync job and clean-up after a project is deleted. */
@Component
class ScmJobs implements JobHandler {

    private final RepositoryService repositories;
    private final JsonMapper json;

    ScmJobs(RepositoryService repositories, JsonMapper json) {
        this.repositories = repositories;
        this.json = json;
    }

    @Override
    public String type() {
        return RepositoryService.SYNC_JOB;
    }

    @Override
    public @Nullable String operation() {
        return "SOURCE_READ";
    }

    @Override
    public JobOutcome handle(JobContext context) {
        UUID projectId = UUID.fromString(json.readTree(context.payloadJson()).get("projectId").asString());
        if (!context.checkAccess()) {
            return JobOutcome.cancelledForPermission("The requester may no longer read this project's source.");
        }
        try {
            repositories.sync(projectId);
            return JobOutcome.succeeded(json.writeValueAsString(java.util.Map.of("projectId", projectId.toString())));
        } catch (ScmErrors.ProviderError e) {
            return context.attempt() < 2 ? JobOutcome.retryLater("SYNC_FAILED", e.getMessage())
                    : JobOutcome.failed("SYNC_FAILED", e.getMessage());
        } catch (AisepException e) {
            return JobOutcome.failed(e.code(), e.getMessage());
        }
    }

    @ApplicationModuleListener
    void on(ProjectDeleted event) {
        repositories.purge(event.projectId());
    }
}
