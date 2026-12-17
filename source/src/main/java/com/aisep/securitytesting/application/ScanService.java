package com.aisep.securitytesting.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.scm.api.SourceStatus;
import com.aisep.securitytesting.application.ScopeService.Target;
import com.aisep.securitytesting.domain.ScanTool;
import com.aisep.securitytesting.domain.TargetType;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScopeRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.api.TestEnvironments;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts scans of the project's own sandbox targets (FR-SCN-001..003). A scan is accepted only
 * inside the confirmed scope: its time window, its tools and its targets. The commands come from
 * {@link ScanCommands}; the sandbox runs them with no network beyond the project's test environment.
 * Results are read from the tool's report when the run finishes ({@link ScanIngestion}).
 */
@Service
public class ScanService {

    public record ScanStarted(UUID scanId, @Nullable UUID runId, @Nullable UUID jobId, String status, String message) {}

    private final JdbcSecurityStore store;
    private final ScopeService scopes;
    private final TestEnvironments environments;
    private final SandboxRuns runs;
    private final SourceStatus source;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;
    private final SecurityProperties properties;

    ScanService(JdbcSecurityStore store, ScopeService scopes, TestEnvironments environments, SandboxRuns runs, SourceStatus source,
            AccessDecisions access, AuditRecorder audit, JsonMapper json, Clock clock, SecurityProperties properties) {
        this.store = store;
        this.scopes = scopes;
        this.environments = environments;
        this.runs = runs;
        this.source = source;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.properties = properties;
    }

    /** The confirmed scope, tool and target a scan request names, or the reason it is refused. */
    record Checked(ScopeRow scope, ScanTool tool, Target target) {}

    @Transactional(readOnly = true)
    public Checked check(UUID actorId, UUID projectId, @Nullable String toolName, @Nullable String targetRef) {
        ScanTool tool;
        try {
            tool = ScanTool.valueOf(toolName == null ? "" : toolName.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_TOOL", "The tool must be one of " + List.of(ScanTool.values()) + ".");
        }
        access.require(AccessRequest.of(actorId, Operation.SCAN_SANDBOX_TARGET, projectId));
        ScopeRow scope = scopes.confirmed(projectId).orElseThrow(() -> new Errors.RuleViolation("NO_SCOPE", "There is no "
                + "confirmed security test scope; a person holding Security Tester confirms one first (FR-SCN-001)."));
        Instant now = clock.instant();
        if (now.isBefore(scope.windowStart()) || !now.isBefore(scope.windowEnd())) {
            throw new Errors.RuleViolation("OUTSIDE_WINDOW", "The confirmed scope allows scans from " + scope.windowStart() + " to "
                    + scope.windowEnd() + ".");
        }
        if (!scopes.tools(scope).contains(tool)) {
            throw new Errors.RuleViolation("TOOL_NOT_IN_SCOPE", tool + " is not in the confirmed scope (" + scopes.tools(scope)
                    + ").");
        }
        List<Target> candidates = scopes.targets(scope).stream().filter(t -> tool.accepts(TargetType.valueOf(t.type()))).toList();
        String ref = targetRef == null ? "" : targetRef.strip();
        Target target;
        if (ref.isEmpty() && candidates.size() == 1) {
            target = candidates.get(0);
        } else {
            target = candidates.stream().filter(t -> t.ref().equals(ref)).findFirst().orElseThrow(() -> new Errors.RuleViolation(
                    "TARGET_NOT_IN_SCOPE", (ref.isEmpty() ? "Name the target" : "'" + ref + "' is not a target of the confirmed "
                            + "scope") + " for " + tool + "; targets: " + candidates.stream().map(Target::ref).toList() + "."));
        }
        if (TargetType.valueOf(target.type()).external()) {
            throw new Errors.RuleViolation("EXTERNAL_NOT_SUPPORTED", "AI-SEP v1 scans only the project's own sandbox targets.");
        }
        if (TargetType.valueOf(target.type()) == TargetType.SOURCE && !source.ready(projectId)) {
            throw new Errors.RuleViolation("NO_SOURCE", "The project has no repository to scan yet.");
        }
        return new Checked(scope, tool, target);
    }

    /** The platform-written commands for a checked request. */
    List<String> commands(UUID projectId, Checked c) {
        TargetType type = TargetType.valueOf(c.target().type());
        return switch (c.tool()) {
            case TRIVY_FS, TRIVY_CONFIG, TRIVY_SECRET -> ScanCommands.trivySource(c.tool());
            case TRIVY_IMAGE -> ScanCommands.trivyImage();
            case DEPENDENCY_CHECK -> ScanCommands.dependencyCheck(projectId.toString());
            case ZAP_BASELINE, ZAP_ACTIVE -> {
                if (type != TargetType.TEST_ENVIRONMENT) {
                    throw new IllegalStateException("ZAP scans test environments");
                }
                String baseUrl = environments.resolve(projectId, c.target().ref()).baseUrl();
                if (baseUrl == null) {
                    throw new Errors.RuleViolation("NO_BASE_URL", c.target().ref() + " has no baseUrl.");
                }
                String plan = ScanCommands.zapPlan(json, baseUrl, c.tool() == ScanTool.ZAP_ACTIVE, properties.activeScanMinutes());
                yield ScanCommands.zap(plan, c.target().authSealed() == null ? null : c.target().authHeaderName(),
                        c.target().authSealed() == null ? null : URI.create(baseUrl).getHost());
            }
            case SONARQUBE -> throw new IllegalStateException("SonarQube is read over its Web API");
        };
    }

    /** Starts a sandbox scan; {@code agentRole} is null for a person. */
    @Transactional
    public ScanStarted startSandboxScan(UUID actorId, @Nullable String agentRole, UUID projectId, @Nullable String toolName,
            @Nullable String targetRef, @Nullable UUID sessionId, @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        if (agentRole != null && !"SECURITY_TESTER".equals(agentRole)) {
            throw new Errors.RuleViolation("ROLE_CANNOT_SCAN", "Only the Security Tester agent runs scans.");
        }
        Checked c = check(actorId, projectId, toolName, targetRef);
        if (c.tool() == ScanTool.SONARQUBE) {
            throw new IllegalStateException("Use the SonarQube import");
        }
        String purpose = agentRole == null ? "MANUAL" : "SECURITY_STAGE";
        SandboxRuns.Started started = runs.startScanRun(actorId, projectId, c.tool().imageName(), commands(projectId, c), purpose,
                false, sessionId, parentJobId, idempotencyKey);
        if (store.scanByRun(started.runId()).isPresent()) {
            ScanRow existing = store.scanByRun(started.runId()).orElseThrow();
            return new ScanStarted(existing.id(), existing.sandboxRunId(), existing.jobId(), existing.status(), "Already started.");
        }
        UUID id = Ids.newId();
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("type", c.target().type());
        target.put("ref", c.target().ref());
        store.insertScan(new ScanRow(id, projectId, c.scope().id(), c.tool().name(), json.writeValueAsString(target),
                c.target().label(), started.runId(), started.jobId(), purpose, "RUNNING", null, actorId, sessionId,
                clock.instant(), null));
        audit.record(AuditEvent.byUser(actorId, "SECURITY_SCAN_STARTED", projectId, Map.of("scan", id.toString(), "tool",
                c.tool().name(), "target", c.target().label(), "scope", c.scope().versionNo()), AuditEvent.Outcome.SUCCESS));
        return new ScanStarted(id, started.runId(), started.jobId(), "RUNNING", c.tool() + " started on " + c.target().label()
                + "; findings are recorded from its report when the run finishes.");
    }
}
