package com.aisep.requirements.application;

import com.aisep.agent.api.AgentSessions;
import com.aisep.ai.api.AgentRole;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.shared.Errors;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** Starts Requirements Analyst runs (SDD 13.2 "POST /projects/{id}/analysis"). */
@Service
public class AnalysisService {

    public enum Mode { EXTRACT, FOLLOW_UP }

    static final String EXTRACT_GOAL = """
            Analyse this project's requirement material.
            1. Read the documents, existing requirements and questions with read_requirements (page through all parts).
            2. Submit candidate requirements that are not yet recorded with submit_extracted_requirements. Each needs \
            a type, priority, testable text, acceptance criteria where possible, and source references to the \
            document version and location it came from.
            3. Check all 12 gap categories (MISSING, AMBIGUOUS, CONTRADICTORY, TECHNOLOGY, INFRASTRUCTURE, DATABASE, \
            SECURITY, INTEGRATION, PERFORMANCE, ACCEPTANCE_CRITERIA, OPERATIONAL, BACKUP_RECOVERY) and apply the \
            architecture, testability, security and operations checklists as lenses. Lenses produce questions only, \
            never designs, test cases or findings.
            4. Submit exactly one consolidated questionnaire with submit_questionnaire, accounting for every category \
            and lens. Do not repeat questions that already exist. Mark a question MANDATORY only when the baseline \
            cannot be approved without its answer.
            5. Record assumptions, constraints, risks and open issues with submit_registers.
            """;

    static final String FOLLOW_UP_GOAL = """
            Review the answers to this project's clarification questions with read_requirements.
            For each answer that creates new ambiguity, submit follow-up questions with submit_followups, linked to \
            the parent question. Do not repeat questions that already exist. Add requirements that the answers \
            establish with submit_extracted_requirements, citing the question as the source, and update the \
            registers with submit_registers.
            """;

    private final AgentSessions sessions;
    private final ProjectDirectory projects;
    private final ProjectLifecycle lifecycle;

    AnalysisService(AgentSessions sessions, ProjectDirectory projects, ProjectLifecycle lifecycle) {
        this.sessions = sessions;
        this.projects = projects;
        this.lifecycle = lifecycle;
    }

    public AgentSessions.Started start(UUID actor, UUID projectId, Mode mode, @Nullable String instructions,
            @Nullable String idempotencyKey) {
        if (instructions != null && instructions.length() > 5000) {
            throw new Errors.BadRequest("INSTRUCTIONS_TOO_LONG", "Additional instructions have at most 5 000 characters.");
        }
        String goal = (mode == Mode.EXTRACT ? EXTRACT_GOAL : FOLLOW_UP_GOAL)
                + (instructions == null || instructions.isBlank() ? "" : "\nAdditional instructions from the user:\n"
                        + instructions.trim());
        AgentSessions.Started started = sessions.start(actor, projectId, AgentRole.REQUIREMENTS_ANALYST, goal, null,
                idempotencyKey);
        if (projects.find(projectId).orElseThrow().state() == ProjectState.DRAFT) {
            lifecycle.transition(projectId, ProjectState.DRAFT, ProjectState.ANALYSIS, actor, "Requirements analysis started");
        }
        return started;
    }
}
