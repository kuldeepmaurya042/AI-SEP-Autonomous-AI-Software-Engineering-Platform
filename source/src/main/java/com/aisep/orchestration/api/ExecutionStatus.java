package com.aisep.orchestration.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.aisep.project.api.Stage;

/** Where execution of a project stands, for release evaluation (REL-03, REL-15). */
public interface ExecutionStatus {

    record Task(String key, String title, String stage, String kind, String status) {}

    /**
     * @param state NOT_STARTED, RUNNING, PAUSED or COMPLETED
     * @param stages each stage's status (NOT_STARTED, IN_PROGRESS, COMPLETE, NOT_PERFORMED, …)
     */
    record Status(String state, Map<String, String> stages, Map<String, @Nullable String> stageReasons, List<Task> tasks) {}

    Status status(UUID projectId);

    /** The artifact hash a stage-completion approval is bound to. */
    String stageHash(UUID projectId, Stage stage);
}
