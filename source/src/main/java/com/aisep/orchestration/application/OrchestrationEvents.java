package com.aisep.orchestration.application;

import com.aisep.defects.api.DefectRaised;
import com.aisep.securitytesting.api.SecurityFindingsRaised;
import com.aisep.approval.api.ApprovalDecided;
import com.aisep.jobs.api.JobEvent;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.requirements.api.ArchitectureChangeRequested;
import com.aisep.requirements.api.ArchitectureChangeResolved;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the engine to the rest of the system: the advance job, finished agent sessions, checkpoint
 * decisions, architecture change requests, a periodic sweep (so no lost event can stall a project)
 * and the approvable artifacts of this module.
 */
@Configuration
class OrchestrationEvents {

    private final ExecutionEngine engine;
    private final JdbcOrchestrationStore store;
    private final JsonMapper json;

    OrchestrationEvents(ExecutionEngine engine, JdbcOrchestrationStore store, JsonMapper json) {
        this.engine = engine;
        this.store = store;
        this.json = json;
    }

    @Bean
    JobHandler advanceJobHandler() {
        return new JobHandler() {
            @Override
            public String type() {
                return ExecutionEngine.ADVANCE_JOB;
            }

            @Override
            public JobOutcome handle(JobContext context) {
                engine.advance(UUID.fromString(json.readTree(context.payloadJson()).get("projectId").asString()));
                return JobOutcome.succeeded();
            }
        };
    }

    /** A task's session ended (or paused): take the next step. */
    @EventListener
    void on(JobEvent event) {
        if (!"job.finished".equals(event.eventType()) || event.projectId() == null) {
            return;
        }
        store.taskByJob(event.jobId()).ifPresent(t -> engine.requestAdvance(t.projectId()));
    }

    @ApplicationModuleListener
    void on(ApprovalDecided event) {
        engine.onDecision(event.projectId(), event.approvalId(), event.checkpoint(), event.decision().name(), event.comment());
    }

    @ApplicationModuleListener
    void on(ArchitectureChangeRequested event) {
        engine.onArchitectureChange(event.projectId(), event.acrKey(), event.title(), event.description());
    }

    @ApplicationModuleListener
    void on(ArchitectureChangeResolved event) {
        if (store.state(event.projectId()).isPresent()) {
            engine.requestAdvance(event.projectId());
        }
    }

    /**
     * A Tester raised a defect while the project executes: development gets a fix task (FR-ORC-014,
     * FR-DEF-004). The engine counts the cycle and pauses for the Owner at the limit. While the run
     * waits for a checkpoint, is paused or has completed, the defect stays in the register (and in the
     * delivery summary) and the Owner decides at the checkpoint (D-163).
     */
    @ApplicationModuleListener
    void on(DefectRaised event) {
        if (store.state(event.projectId()).filter(s -> "RUNNING".equals(s.status())).isEmpty()) {
            return;
        }
        engine.requestFix(event.projectId(), "Fix " + event.key() + ": " + event.title(), "Defect " + event.key() + " ("
                + event.severity() + ") was raised from " + ("TEST_EXECUTION".equals(event.source()) ? "a failed test execution"
                        : "a manual report") + ". Read it with read_defects, move it to IN_PROGRESS with update_defect, fix it, "
                + "commit, and move it to FIXED with the fix commit. A Tester verifies the fix; you cannot close it.",
                event.raisedBy());
    }

    /**
     * New confirmed Critical or High security findings while the project executes: development gets
     * one fix task for them (SDD 7.2 step 6), counted against the cycle limit (D-170).
     */
    @ApplicationModuleListener
    void on(SecurityFindingsRaised event) {
        if (store.state(event.projectId()).filter(s -> "RUNNING".equals(s.status())).isEmpty()) {
            return;
        }
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < event.keys().size(); i++) {
            list.append("- ").append(event.keys().get(i)).append(": ").append(event.titles().get(i)).append('\n');
        }
        engine.requestFix(event.projectId(), "Fix security findings " + String.join(", ", event.keys()), "The Security Tester's "
                + "checks reported these confirmed Critical or High findings:\n" + list + "Read each with read_security if you hold "
                + "it, otherwise from the linked defects; fix, commit and report the fix commit. The Security Tester verifies by "
                + "re-running the originating check.", event.requestedBy());
    }

    /** Safety net: every running execution takes a step every minute even if an event was lost. */
    @Scheduled(fixedDelayString = "${aisep.orchestration.sweep:PT60S}", initialDelayString = "PT30S")
    void sweep() {
        store.runningProjects().forEach(engine::requestAdvance);
    }
}
