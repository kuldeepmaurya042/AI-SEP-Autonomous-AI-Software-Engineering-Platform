package com.aisep.securitytesting.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.platform.api.CredentialCipher;
import com.aisep.securitytesting.domain.ScanTool;
import com.aisep.securitytesting.domain.TargetType;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScopeRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.SonarQubeClient;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.api.TestEnvironments;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security test scopes (FR-SCN-001, FR-SCN-002): targets, allowed tools, time window and an
 * authorization statement. A Security Tester (person or agent) proposes a scope; only a person
 * holding SECURITY_TESTER confirms it, and only a confirmed scope admits scans. In v1 the targets are
 * the project's own sandbox targets only (D-167).
 */
@Service
public class ScopeService {

    /** A target as proposed; {@code authHeaderValue} (for authenticated ZAP scans) is stored encrypted. */
    public record TargetInput(@Size(max = 64) String type, @Size(max = 300) String ref, @Nullable @Size(max = 300) String authHeaderName, @Nullable @Size(max = 4096) String authHeaderValue) {}

    public record ScopeInput(@Nullable @Size(max = 50) List<@jakarta.validation.Valid TargetInput> targets, @Nullable @Size(max = 20) List<@Size(max = 64) String> tools, @Nullable Instant windowStart,
            @Nullable Instant windowEnd, @Nullable @Size(max = 5000) String authorizationStatement) {}

    /** A stored target; the authentication value never leaves this module. */
    public record Target(String type, String ref, String label, @Nullable String authHeaderName, @Nullable String authSealed) {
        public String key() {
            return type + ":" + ref;
        }
    }

    /** A scope as shown: authentication values are replaced by a flag. */
    public record ScopeView(UUID id, int version, String status, List<Map<String, Object>> targets, List<String> tools,
            Instant windowStart, Instant windowEnd, String authorizationStatement, UUID createdBy, @Nullable UUID agentSessionId,
            @Nullable UUID confirmedBy, @Nullable Instant confirmedAt, Instant createdAt, boolean active) {}

    private final JdbcSecurityStore store;
    private final TestEnvironments environments;
    private final SandboxRuns runs;
    private final SonarQubeClient sonar;
    private final CredentialCipher cipher;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    ScopeService(JdbcSecurityStore store, TestEnvironments environments, SandboxRuns runs, SonarQubeClient sonar,
            CredentialCipher cipher, AccessDecisions access, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.store = store;
        this.environments = environments;
        this.runs = runs;
        this.sonar = sonar;
        this.cipher = cipher;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    static String context(UUID scopeId) {
        return "security_scopes:" + scopeId;
    }

    /** Proposes a scope (SCAN_SANDBOX_TARGET); it admits no scan until a person confirms it. */
    @Transactional
    public ScopeView propose(UUID actorId, UUID projectId, ScopeInput in, @Nullable UUID sessionId) {
        access.require(AccessRequest.of(actorId, Operation.SCAN_SANDBOX_TARGET, projectId));
        List<String> problems = new ArrayList<>();
        Instant now = clock.instant();
        if (in.windowStart() == null || in.windowEnd() == null) {
            problems.add("give the time window (start and end)");
        } else {
            if (!in.windowEnd().isAfter(in.windowStart())) {
                problems.add("the window must end after it starts");
            }
            if (!in.windowEnd().isAfter(now)) {
                problems.add("the window has already ended");
            }
            if (Duration.between(in.windowStart(), in.windowEnd()).compareTo(Duration.ofDays(90)) > 0) {
                problems.add("the window is at most 90 days");
            }
        }
        String statement = in.authorizationStatement() == null ? "" : in.authorizationStatement().strip();
        if (statement.length() < 20 || statement.length() > 5000) {
            problems.add("state the authorization (20 to 5000 characters): who allows these tests, on what, and when");
        }
        Set<ScanTool> tools = new LinkedHashSet<>();
        for (String t : in.tools() == null ? List.<String>of() : in.tools()) {
            try {
                tools.add(ScanTool.valueOf(t.strip().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                problems.add("'" + t + "' is not a tool " + List.of(ScanTool.values()));
            }
        }
        if (tools.isEmpty()) {
            problems.add("allow at least one tool");
        }
        UUID id = Ids.newId();
        List<Target> targets = new ArrayList<>();
        Set<String> keys = new LinkedHashSet<>();
        for (TargetInput t : in.targets() == null ? List.<TargetInput>of() : in.targets()) {
            try {
                Target target = target(projectId, id, t);
                if (!keys.add(target.key())) {
                    problems.add(target.label() + " is listed twice");
                }
                targets.add(target);
            } catch (Errors.BadRequest e) {
                problems.add(e.getMessage());
            }
        }
        if (targets.isEmpty()) {
            problems.add("name at least one target");
        }
        for (ScanTool tool : tools) {
            if (targets.stream().noneMatch(t -> tool.accepts(TargetType.valueOf(t.type())))) {
                problems.add(tool + " needs a target of type " + tool.targets());
            }
            if (tool == ScanTool.SONARQUBE && !sonar.configured()) {
                problems.add("SONARQUBE needs a SonarQube server; an administrator configures it under Security settings");
            }
        }
        if (!problems.isEmpty()) {
            throw new Errors.BadRequest("INVALID_SCOPE", "The scope is not valid: " + String.join("; ", problems) + ".");
        }
        store.lockProject(projectId);
        ScopeRow row = new ScopeRow(id, projectId, store.nextScopeVersion(projectId), json.writeValueAsString(targets),
                json.writeValueAsString(tools.stream().map(Enum::name).toList()), in.windowStart(), in.windowEnd(), statement,
                "DRAFT", actorId, sessionId, null, null, now);
        store.insertScope(row);
        audit.record(AuditEvent.byUser(actorId, "SECURITY_SCOPE_PROPOSED", projectId, Map.of("scope", id.toString(), "version",
                row.versionNo(), "targets", targets.stream().map(Target::label).toList(), "tools", tools.stream().map(Enum::name)
                        .toList()), AuditEvent.Outcome.SUCCESS));
        return view(store.scope(id).orElseThrow());
    }

    private Target target(UUID projectId, UUID scopeId, TargetInput t) {
        TargetType type;
        try {
            type = TargetType.valueOf(t.type() == null ? "" : t.type().strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_TARGET", "'" + t.type() + "' is not a target type " + List.of(TargetType.values()));
        }
        String ref = t.ref() == null ? "" : t.ref().strip();
        String label;
        switch (type) {
            case TEST_ENVIRONMENT -> {
                TestEnvironments.Resolved env = environments.resolve(projectId, ref);
                if (env.baseUrl() == null) {
                    throw new Errors.BadRequest("INVALID_TARGET", ref + " has no baseUrl to scan");
                }
                ref = env.asset();
                label = "test environment " + ref + " (" + env.baseUrl() + ")";
            }
            case SOURCE -> {
                ref = "repository";
                label = "source snapshot";
            }
            case IMAGE -> {
                if (runs.activeImageDigest(ref).isEmpty()) {
                    throw new Errors.BadRequest("INVALID_TARGET", "'" + ref + "' is not an active registered image");
                }
                label = "image " + ref;
            }
            case SONARQUBE_PROJECT -> {
                if (!ref.matches("[A-Za-z0-9_.:\\-]{1,400}")) {
                    throw new Errors.BadRequest("INVALID_TARGET", "give the SonarQube project key");
                }
                label = "SonarQube project " + ref;
            }
            case EXTERNAL_URL -> throw new Errors.BadRequest("INVALID_TARGET", "AI-SEP v1 scans only the project's own sandbox "
                    + "targets (test environments, source, registered images, SonarQube project)");
            default -> throw new IllegalStateException();
        }
        String headerName = null;
        String sealed = null;
        if (t.authHeaderName() != null && !t.authHeaderName().isBlank()) {
            if (type != TargetType.TEST_ENVIRONMENT) {
                throw new Errors.BadRequest("INVALID_TARGET", "authentication applies to web targets only");
            }
            headerName = t.authHeaderName().strip();
            if (!headerName.matches("[A-Za-z0-9-]{1,100}") || t.authHeaderValue() == null || t.authHeaderValue().isBlank()
                    || t.authHeaderValue().length() > 4000 || t.authHeaderValue().contains("\n")) {
                throw new Errors.BadRequest("INVALID_TARGET", "authentication needs a header name and a one-line value");
            }
            sealed = cipher.encrypt(t.authHeaderValue().strip(), context(scopeId));
        }
        return new Target(type.name(), ref, label, headerName, sealed);
    }

    /** Confirms a draft (SCAN_SANDBOX_TARGET, people only): it replaces the confirmed scope. */
    @Transactional
    public ScopeView confirm(UUID actorId, UUID scopeId) {
        ScopeRow s = store.scopeForUpdate(scopeId).orElseThrow(() -> new Errors.NotFound("The scope"));
        access.require(AccessRequest.of(actorId, Operation.SCAN_SANDBOX_TARGET, s.projectId()));
        if (!"DRAFT".equals(s.status())) {
            throw new Errors.Conflict("NOT_DRAFT", "Scope v" + s.versionNo() + " is " + s.status().toLowerCase(Locale.ROOT) + ".");
        }
        if (!s.windowEnd().isAfter(clock.instant())) {
            throw new Errors.RuleViolation("WINDOW_ENDED", "The scope's window has ended; propose a new scope.");
        }
        store.lockProject(s.projectId());
        store.supersedeConfirmed(s.projectId());
        store.confirmScope(s.id(), actorId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "SECURITY_SCOPE_CONFIRMED", s.projectId(), Map.of("scope", s.id().toString(),
                "version", s.versionNo(), "statement", s.authorizationStatement()), AuditEvent.Outcome.SUCCESS));
        return view(store.scope(s.id()).orElseThrow());
    }

    List<Target> targets(ScopeRow s) {
        return json.readValue(s.targetsJson(), new TypeReference<List<Target>>() {});
    }

    List<ScanTool> tools(ScopeRow s) {
        return List.of(json.readValue(s.toolsJson(), String[].class)).stream().map(ScanTool::valueOf).toList();
    }

    String authValue(ScopeRow s, Target t) {
        return cipher.decrypt(java.util.Objects.requireNonNull(t.authSealed()), context(s.id()));
    }

    /** The confirmed scope, if any. */
    @Transactional(readOnly = true)
    public Optional<ScopeRow> confirmed(UUID projectId) {
        return store.confirmedScope(projectId);
    }

    @Transactional(readOnly = true)
    public List<ScopeView> scopes(UUID projectId) {
        return store.scopes(projectId).stream().map(this::view).toList();
    }

    ScopeView view(ScopeRow s) {
        List<Map<String, Object>> targets = new ArrayList<>();
        for (Target t : targets(s)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", t.type());
            m.put("ref", t.ref());
            m.put("label", t.label());
            m.put("authenticated", t.authSealed() != null);
            if (t.authHeaderName() != null) {
                m.put("authHeaderName", t.authHeaderName());
            }
            targets.add(m);
        }
        Instant now = clock.instant();
        return new ScopeView(s.id(), s.versionNo(), s.status(), targets, tools(s).stream().map(Enum::name).toList(), s.windowStart(),
                s.windowEnd(), s.authorizationStatement(), s.createdBy(), s.agentSessionId(), s.confirmedBy(), s.confirmedAt(),
                s.createdAt(), "CONFIRMED".equals(s.status()) && !now.isBefore(s.windowStart()) && now.isBefore(s.windowEnd()));
    }
}
