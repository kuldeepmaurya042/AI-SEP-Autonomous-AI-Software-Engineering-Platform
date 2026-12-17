package com.aisep.requirements.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * A baseline draft waiting for approval covers exactly the content it froze. When requirements,
 * answers or registers change meanwhile, the draft is withdrawn and the project returns to
 * clarification, so nobody approves content that is no longer current (FR-APR-005).
 */
@Component
class DraftGuard {

    private final JdbcRequirementStore store;
    private final ProjectDirectory projects;
    private final ProjectLifecycle lifecycle;
    private final AuditRecorder audit;
    private final Clock clock;

    DraftGuard(JdbcRequirementStore store, ProjectDirectory projects, ProjectLifecycle lifecycle, AuditRecorder audit,
            Clock clock) {
        this.store = store;
        this.projects = projects;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.clock = clock;
    }

    void contentChanged(UUID projectId, UUID actor) {
        if (projects.find(projectId).orElseThrow().state() != ProjectState.BASELINE_PENDING) {
            return;
        }
        store.baselines(projectId).stream().filter(b -> "PENDING_APPROVAL".equals(b.status())).forEach(b -> {
            store.setBaselineStatus(b.id(), "SUPERSEDED", null, clock.instant());
            audit.record(AuditEvent.byUser(actor, "BASELINE_DRAFT_WITHDRAWN", projectId,
                    Map.of("baselineNo", b.baselineNo(), "reason", "content changed"), AuditEvent.Outcome.SUCCESS));
        });
        lifecycle.transition(projectId, ProjectState.BASELINE_PENDING, ProjectState.CLARIFICATION, actor,
                "Requirements changed while the baseline draft waited for approval");
    }
}
