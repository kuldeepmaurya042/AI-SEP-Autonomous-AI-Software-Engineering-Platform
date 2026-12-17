package com.aisep.orchestration.application;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.ContentScope;
import com.aisep.ai.api.AgentDefinitions;
import com.aisep.ai.api.AgentRole;
import com.aisep.governance.api.ContentGate;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.project.api.Stage;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.scm.api.SourceStatus;
import com.aisep.shared.Errors;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * The pre-flight check (FR-ORC-003): every stage with whether the requester can run it now. Read
 * fresh each time; nothing is assumed from earlier checks.
 */
@Service
public class PreflightService {

    public enum StageAvailability { AVAILABLE, UNAVAILABLE_CAPABILITY, BLOCKED_INPUT, BLOCKED_OPT_IN, NOT_IN_SCOPE, COMPLETE }

    public record StageResult(Stage stage, boolean inScope, StageAvailability status, @Nullable String reason) {}

    public record Report(UUID projectId, UUID userId, List<StageResult> stages, boolean canStart, @Nullable String blocker) {}

    static final Map<Stage, AgentRole> ROLES = Map.of(Stage.ARCHITECTURE, AgentRole.ARCHITECT, Stage.DEVELOPMENT,
            AgentRole.DEVELOPER, Stage.TESTING, AgentRole.TESTER, Stage.SECURITY_REVIEW, AgentRole.SECURITY_TESTER,
            Stage.DOCUMENTATION, AgentRole.DOCUMENTATION);

    static final Map<Stage, ContentScope> SCOPES = Map.of(Stage.ARCHITECTURE, ContentScope.REQ_DOCS, Stage.DEVELOPMENT,
            ContentScope.SOURCE_CODE, Stage.TESTING, ContentScope.SOURCE_CODE, Stage.SECURITY_REVIEW, ContentScope.SOURCE_CODE,
            Stage.DOCUMENTATION, ContentScope.SOURCE_CODE);

    private final ProjectDirectory projects;
    private final Capabilities capabilities;
    private final ContentGate gate;
    private final BaselineQuery baselines;
    private final SourceStatus source;
    private final AgentDefinitions definitions;
    private final JdbcOrchestrationStore store;

    PreflightService(ProjectDirectory projects, Capabilities capabilities, ContentGate gate, BaselineQuery baselines,
            SourceStatus source, AgentDefinitions definitions, JdbcOrchestrationStore store) {
        this.projects = projects;
        this.capabilities = capabilities;
        this.gate = gate;
        this.baselines = baselines;
        this.source = source;
        this.definitions = definitions;
        this.store = store;
    }

    public Report check(UUID projectId, UUID userId) {
        ProjectSummary p = projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        Set<Capability> held = capabilities.capabilitiesOf(List.of(userId)).getOrDefault(userId, Set.of());
        Set<String> complete = store.stages(projectId).stream().filter(s -> "COMPLETE".equals(s.status()))
                .map(JdbcOrchestrationStore.StageRow::stage).collect(Collectors.toSet());
        boolean baseline = baselines.approved(projectId).isPresent();
        boolean repoReady = source.ready(projectId);
        List<StageResult> out = new ArrayList<>();
        for (Stage s : Stage.values()) {
            boolean inScope = p.targetScope().contains(s);
            StageAvailability status;
            String reason = null;
            if (!inScope) {
                status = StageAvailability.NOT_IN_SCOPE;
                reason = "Outside the target scope; it will be recorded as not performed.";
            } else if (complete.contains(s.name())) {
                status = StageAvailability.COMPLETE;
            } else if (!held.contains(s.capability())) {
                status = StageAvailability.UNAVAILABLE_CAPABILITY;
                reason = "You do not hold the " + s.capability() + " capability.";
            } else if (!gate.allows(projectId, Set.of(SCOPES.get(s)))) {
                status = StageAvailability.BLOCKED_OPT_IN;
                reason = "The cloud AI opt-in for " + SCOPES.get(s) + " is not approved.";
            } else if (!baseline) {
                status = StageAvailability.BLOCKED_INPUT;
                reason = "The requirements baseline is not approved.";
            } else if (s != Stage.ARCHITECTURE && !repoReady
                    && (s == Stage.DEVELOPMENT || !p.targetScope().contains(Stage.DEVELOPMENT))) {
                status = StageAvailability.BLOCKED_INPUT;
                reason = "The project's repository is not set up and synchronised (Development section).";
            } else if (definitions.active(ROLES.get(s)).modelId() == null) {
                status = StageAvailability.BLOCKED_INPUT;
                reason = "No model is assigned to the " + ROLES.get(s) + " agent (administrator, AI page).";
            } else {
                status = StageAvailability.AVAILABLE;
            }
            out.add(new StageResult(s, inScope, status, reason));
        }
        String blocker = null;
        boolean anyRunnable = out.stream().anyMatch(r -> r.status() == StageAvailability.AVAILABLE);
        if (!anyRunnable) {
            blocker = "No stage in the target scope can run for you now.";
        }
        return new Report(projectId, userId, out, anyRunnable, blocker);
    }
}
