package com.aisep.securitytesting.api;

import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/** Whether the security assessment of a project is complete (REL-08): a confirmed scope whose tools all ran. */
public interface SecurityAssessment {

    /** One tool of the confirmed scope and whether a scan of it was ingested. */
    record ToolStatus(String tool, boolean ran, @Nullable String lastRun, @Nullable String reason, @Nullable UUID scanId,
            @Nullable UUID runId) {}

    record Status(boolean scopeConfirmed, @Nullable Integer scopeVersion, List<ToolStatus> tools,
            List<String> blockingFindings) {
        public boolean complete() {
            return scopeConfirmed && !tools.isEmpty() && tools.stream().allMatch(ToolStatus::ran);
        }
    }

    Status status(UUID projectId);
}
