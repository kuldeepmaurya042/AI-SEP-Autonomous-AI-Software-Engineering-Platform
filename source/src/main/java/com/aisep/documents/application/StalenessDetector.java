package com.aisep.documents.application;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.documents.infrastructure.JdbcDocumentStore.VersionRow;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.spi.RunObserver;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Flags documents whose inputs changed (FR-DGN-008). Every current version records the version of
 * each dataset it was built from and the approved baseline; when any of them differs now — a new
 * commit, a new baseline, new test executions, scans or other evidence — the version becomes
 * REVIEW_REQUIRED with the changed inputs named. Runs on a schedule, when documents are listed and
 * when a sandbox run or decision may have changed records.
 */
@Component
public class StalenessDetector implements RunObserver {

    private static final Logger log = LoggerFactory.getLogger(StalenessDetector.class);
    static final Set<String> CHECKED = Set.of("INCOMPLETE", "COMPLETE", "PENDING_APPROVAL", "APPROVED", "REJECTED");

    private final JdbcDocumentStore store;
    private final DocumentSources sources;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final SandboxRuns runs;

    StalenessDetector(JdbcDocumentStore store, DocumentSources sources, AuditRecorder audit, JsonMapper json, SandboxRuns runs) {
        this.store = store;
        this.sources = sources;
        this.audit = audit;
        this.json = json;
        this.runs = runs;
    }

    /** A finished build, test or scan run may have added evidence or a commit. */
    @Override
    public @Nullable String runFinished(UUID runId) {
        runs.run(runId).filter(r -> !"RENDER".equals(r.kind())).ifPresent(r -> {
            try {
                check(r.projectId());
            } catch (RuntimeException e) {
                log.warn("Staleness check after run {} failed: {}", runId, e.toString());
            }
        });
        return null;
    }

    @Scheduled(fixedDelayString = "${aisep.documents.staleness-interval:PT5M}", initialDelayString = "PT1M")
    void scheduled() {
        for (UUID projectId : store.projectsWithDocuments()) {
            try {
                check(projectId);
            } catch (RuntimeException e) {
                log.warn("Staleness check failed for project {}: {}", projectId, e.toString());
            }
        }
    }

    /** Checks the project's current versions; returns how many were flagged. */
    @Transactional
    public int check(UUID projectId) {
        Map<String, String> versions = new HashMap<>();
        Map<String, String> context = null;
        int flagged = 0;
        for (VersionRow v : store.currentVersions(projectId)) {
            if (!CHECKED.contains(v.status())) {
                continue;
            }
            JsonNode inputs = json.readTree(v.inputsJson());
            List<String> changed = new ArrayList<>();
            for (var e : inputs.path("datasets").properties()) {
                String now = versions.computeIfAbsent(e.getKey(), n -> sources.version(projectId, n));
                if (!now.equals(e.getValue().asString(""))) {
                    changed.add(e.getKey());
                }
            }
            if (context == null) {
                context = sources.context(projectId);
            }
            String recordedBaseline = inputs.path("context").path("baselineNo").asString("");
            if (!recordedBaseline.equals(context.getOrDefault("baselineNo", ""))) {
                changed.add("requirement baseline " + (recordedBaseline.isEmpty() ? "none" : recordedBaseline) + " → "
                        + context.getOrDefault("baselineNo", "none"));
            }
            if (changed.isEmpty()) {
                continue;
            }
            String reason = "Inputs changed since this version was generated: " + String.join(", ", changed);
            if (store.setStatus(v.id(), v.status(), "REVIEW_REQUIRED", reason.length() > 1000 ? reason.substring(0, 1000) : reason)
                    == 1) {
                flagged++;
                audit.record(AuditEvent.bySystem("DOCUMENT_REVIEW_REQUIRED", projectId, Map.of("versionId", v.id().toString(),
                        "previousStatus", v.status(), "changed", String.join(",", changed)), AuditEvent.Outcome.SUCCESS));
            }
        }
        return flagged;
    }
}
