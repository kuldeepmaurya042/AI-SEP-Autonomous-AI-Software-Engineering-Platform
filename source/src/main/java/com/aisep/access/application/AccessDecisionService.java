package com.aisep.access.application;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecision.DenyReason;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.AdminAccess;
import com.aisep.access.api.Audience;
import com.aisep.access.api.Capability;
import com.aisep.access.api.ContentScope;
import com.aisep.access.api.OperationSpec;
import com.aisep.access.api.ProjectRole;
import com.aisep.access.infrastructure.JdbcCapabilityStore;
import com.aisep.access.spi.BudgetPolicy;
import com.aisep.access.spi.DestructiveAuthorizationPolicy;
import com.aisep.access.spi.OptInPolicy;
import com.aisep.access.spi.ProjectAccessPolicy;
import com.aisep.access.spi.SubjectDirectory;
import com.aisep.access.spi.SubjectDirectory.Subject;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import com.aisep.access.api.Operation;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.UUID;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Evaluates the ten checks of SRS 4.4 in order against fresh database reads (SDD 5.4, ADR-06).
 * Checks answered by modules that are not installed yet fail closed with {@code POLICY_UNAVAILABLE}.
 * Denials are audited with their reason; the reason never reaches the client (ERR-02).
 * Step 1 (session and MFA state) is enforced for web requests by the security filter chain before
 * this runs; job steps have no session and are bound to the requester's current account state.
 * Step 6 (operation permitted for the capability) holds by construction of the catalogue, where
 * each operation names the capabilities it belongs to.
 */
@Service
class AccessDecisionService implements AccessDecisions {

    private static final AccessDecision ALLOW = new AccessDecision.Allow();

    private final SubjectDirectory subjects;
    private final JdbcCapabilityStore capabilities;
    private final ObjectProvider<ProjectAccessPolicy> projects;
    private final ObjectProvider<OptInPolicy> optIns;
    private final ObjectProvider<BudgetPolicy> budgets;
    private final ObjectProvider<DestructiveAuthorizationPolicy> destructive;
    private final AuditRecorder audit;
    private final ObjectProvider<MeterRegistry> meters;

    AccessDecisionService(
            SubjectDirectory subjects,
            JdbcCapabilityStore capabilities,
            ObjectProvider<ProjectAccessPolicy> projects,
            ObjectProvider<OptInPolicy> optIns,
            ObjectProvider<BudgetPolicy> budgets,
            ObjectProvider<DestructiveAuthorizationPolicy> destructive,
            AuditRecorder audit, ObjectProvider<MeterRegistry> meters) {
        this.meters = meters;
        this.subjects = subjects;
        this.capabilities = capabilities;
        this.projects = projects;
        this.optIns = optIns;
        this.budgets = budgets;
        this.destructive = destructive;
        this.audit = audit;
    }

    @Override
    @Transactional(readOnly = true)
    public AccessDecision decide(AccessRequest request) {
        Evaluation evaluation = evaluate(request, null);
        if (evaluation.reason != null) {
            Map<String, Object> target = new HashMap<>();
            target.put("operation", request.operation().name());
            target.put("reason", evaluation.reason.name());
            audit.recordIndependently(new AuditEvent(request.userId(), AuditEvent.ActorType.USER, "ACCESS_DENIED",
                    request.projectId(), target, AuditEvent.Outcome.DENIED));
            MeterRegistry registry = meters.getIfAvailable();
            if (registry != null) {
                Counter.builder("aisep.access.denied").tag("operation", request.operation().name()).tag("reason", evaluation.reason.name())
                        .description("Denied access decisions (NFR-OBS-02)").register(registry).increment();
            }
            return new AccessDecision.Deny(evaluation.reason);
        }
        if (evaluation.adminNonMember) {
            audit.recordIndependently(AuditEvent.byUser(request.userId(), "ADMIN_NON_MEMBER_ACCESS", request.projectId(),
                    Map.of("operation", request.operation().name()), AuditEvent.Outcome.SUCCESS));
        }
        return ALLOW;
    }

    @Override
    @Transactional
    public boolean consumeDestructiveAuthorization(AccessRequest request) {
        if (!request.operation().spec().destructive()) {
            throw new IllegalArgumentException(request.operation() + " is not destructive");
        }
        DestructiveAuthorizationPolicy policy = destructive.getIfAvailable();
        return policy != null && policy.consume(request.userId(), request.projectId(), request.operation(), targetOf(request));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean wouldAllow(AccessRequest request) {
        return evaluate(request, null).reason == null;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<Operation> allowedOperations(UUID userId, @Nullable UUID projectId,
            Collection<Operation> operations) {
        Memo memo = new Memo();
        memo.skipDestructiveAuthorization = true;
        Set<Operation> result = EnumSet.noneOf(Operation.class);
        for (Operation op : operations) {
            if (op.spec().projectScoped() != (projectId != null)) {
                continue;
            }
            if (evaluate(AccessRequest.of(userId, op, projectId), memo).reason == null) {
                result.add(op);
            }
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<Operation, String> unavailableOperations(UUID userId, @Nullable UUID projectId,
            Collection<Operation> operations) {
        Memo memo = new Memo();
        memo.skipDestructiveAuthorization = true;
        java.util.Map<Operation, String> result = new java.util.EnumMap<>(Operation.class);
        for (Operation op : operations) {
            if (op.spec().projectScoped() != (projectId != null)) {
                continue;
            }
            DenyReason reason = evaluate(AccessRequest.of(userId, op, projectId), memo).reason;
            if (reason != null) {
                result.put(op, explain(reason, op.spec(), memo));
            }
        }
        return result;
    }

    /** A user-facing reason for a denial (NFR-USE-02); never mentions other users or internals. */
    static String explain(DenyReason reason, OperationSpec spec, Memo memo) {
        return switch (reason) {
            case ROLE_INSUFFICIENT -> "Only administrators can do this.";
            case NOT_A_MEMBER -> "Only members of this project can do this.";
            case PROJECT_ROLE_INSUFFICIENT -> "Needs the " + label(spec.minProjectRole()) + " project role"
                    + (memo.role != null && memo.role.isPresent() ? " (yours is " + label(memo.role.get()) + ")." : ".");
            case CAPABILITY_MISSING -> "Needs the " + spec.capabilities().stream().map(Capability::label).sorted()
                    .collect(java.util.stream.Collectors.joining(" or ")) + " capability, which an administrator grants.";
            case STATE_FORBIDS -> "Not possible in the project's current state.";
            case OPT_IN_MISSING -> "Needs the project's cloud AI opt-in for "
                    + (spec.cloudScope() == ContentScope.SOURCE_CODE ? "source code" : "requirement documents") + ".";
            case BUDGET_EXHAUSTED -> "The AI budget for you or this project is used up for this period.";
            case DESTRUCTIVE_AUTHORIZATION_MISSING -> "Needs a second administrator's authorization.";
            case ACCOUNT_INACTIVE, ACCOUNT_LOCKED, UNKNOWN_USER, NOT_AUTHENTICATED -> "Your account cannot do this now.";
            case PROJECT_REQUIRED, PROJECT_NOT_FOUND, POLICY_UNAVAILABLE -> "Not available in this installation.";
        };
    }

    private static String label(@Nullable ProjectRole role) {
        return role == null ? "?" : role.name().charAt(0) + role.name().substring(1).toLowerCase(java.util.Locale.ROOT);
    }

    /** Per-call cache so a batch of evaluations reads account, capabilities and membership once. */
    private static final class Memo {
        @Nullable Optional<Subject> subject;
        @Nullable Set<Capability> capabilities;
        @Nullable Optional<ProjectRole> role;
        /** The project's state test, read once per batch (empty: the project does not exist). */
        @Nullable Optional<java.util.function.Predicate<Operation>> state;
        final java.util.Map<java.util.Set<com.aisep.access.api.ContentScope>, Boolean> covers = new java.util.HashMap<>();
        @Nullable Boolean budgetExhausted;
        /** UI hint only: destructive operations are offered when all checks but the authorization pass. */
        boolean skipDestructiveAuthorization;
    }

    /** The target of a destructive operation; by default the project itself. */
    private static @Nullable String targetOf(AccessRequest request) {
        if (request.destructiveTarget() != null) {
            return request.destructiveTarget();
        }
        return request.projectId() == null ? null : request.projectId().toString();
    }

    private record Evaluation(@Nullable DenyReason reason, boolean adminNonMember) {
        static Evaluation deny(DenyReason reason) {
            return new Evaluation(reason, false);
        }
    }

    private Evaluation evaluate(AccessRequest request, @Nullable Memo memo) {
        OperationSpec spec = request.operation().spec();
        if (spec.audience() == Audience.PUBLIC) {
            return new Evaluation(null, false);
        }
        // 2. Account active and not locked
        Optional<Subject> found;
        if (memo != null && memo.subject != null) {
            found = memo.subject;
        } else {
            found = subjects.find(request.userId());
            if (memo != null) {
                memo.subject = found;
            }
        }
        if (found.isEmpty()) {
            return Evaluation.deny(DenyReason.UNKNOWN_USER);
        }
        Subject subject = found.get();
        if (!subject.active()) {
            return Evaluation.deny(DenyReason.ACCOUNT_INACTIVE);
        }
        if (subject.locked()) {
            return Evaluation.deny(DenyReason.ACCOUNT_LOCKED);
        }
        // 3. Application role
        if (spec.audience() == Audience.ADMIN && !subject.admin()) {
            return Evaluation.deny(DenyReason.ROLE_INSUFFICIENT);
        }
        // 4. Project membership and project role
        boolean adminNonMember = false;
        if (spec.projectScoped()) {
            if (request.projectId() == null) {
                return Evaluation.deny(DenyReason.PROJECT_REQUIRED);
            }
            ProjectAccessPolicy policy = projects.getIfAvailable();
            if (policy == null) {
                return Evaluation.deny(DenyReason.POLICY_UNAVAILABLE);
            }
            boolean exists;
            if (memo != null) {
                if (memo.state == null) {
                    memo.state = policy.stateSnapshot(request.projectId());
                }
                exists = memo.state.isPresent();
            } else {
                exists = policy.exists(request.projectId());
            }
            if (!exists) {
                return Evaluation.deny(DenyReason.PROJECT_NOT_FOUND);
            }
            if (spec.audience() != Audience.ADMIN) {
                Optional<ProjectRole> role;
                if (memo != null && memo.role != null) {
                    role = memo.role;
                } else {
                    role = policy.memberRole(request.projectId(), request.userId());
                    if (memo != null) {
                        memo.role = role;
                    }
                }
                if (role.isEmpty()) {
                    if (!subject.admin() || spec.adminAccess() == AdminAccess.NONE) {
                        return Evaluation.deny(DenyReason.NOT_A_MEMBER);
                    }
                    adminNonMember = spec.adminAccess() == AdminAccess.READ;
                } else if (spec.minProjectRole() != null && !role.get().atLeast(spec.minProjectRole())) {
                    if (!subject.admin() || spec.adminAccess() != AdminAccess.ACT) {
                        return Evaluation.deny(DenyReason.PROJECT_ROLE_INSUFFICIENT);
                    }
                }
            }
        }
        // 5–6. Agent capability (an administrator needs it like anyone else, SRS 4.1)
        if (!spec.capabilities().isEmpty()) {
            Set<Capability> held;
            if (memo != null && memo.capabilities != null) {
                held = memo.capabilities;
            } else {
                held = capabilities.capabilitiesOf(request.userId());
                if (memo != null) {
                    memo.capabilities = held;
                }
            }
            if (spec.capabilities().stream().noneMatch(held::contains)) {
                return Evaluation.deny(DenyReason.CAPABILITY_MISSING);
            }
        }
        // 7. Workflow state
        if (spec.projectScoped()) {
            ProjectAccessPolicy policy = projects.getIfAvailable();
            boolean allows = policy != null && (memo != null && memo.state != null && memo.state.isPresent()
                    ? memo.state.get().test(request.operation())
                    : policy.stateAllows(request.projectId(), request.operation()));
            if (!allows) {
                return Evaluation.deny(policy == null ? DenyReason.POLICY_UNAVAILABLE : DenyReason.STATE_FORBIDS);
            }
        }
        // 8. Cloud AI opt-in for the content this step sends; an AI operation always sends its own scope
        java.util.Set<com.aisep.access.api.ContentScope> scopes = new java.util.HashSet<>(request.contentScopes());
        if (spec.cloudScope() != null) {
            scopes.add(spec.cloudScope());
        }
        if (!scopes.isEmpty()) {
            OptInPolicy policy = optIns.getIfAvailable();
            if (policy == null || request.projectId() == null) {
                return Evaluation.deny(policy == null ? DenyReason.POLICY_UNAVAILABLE : DenyReason.PROJECT_REQUIRED);
            }
            boolean covered = memo == null ? policy.covers(request.projectId(), scopes)
                    : memo.covers.computeIfAbsent(java.util.Set.copyOf(scopes), k -> policy.covers(request.projectId(), k));
            if (!covered) {
                return Evaluation.deny(DenyReason.OPT_IN_MISSING);
            }
        }
        // 9. Budgets, for operations that call the AI provider
        if (spec.cloudScope() != null) {
            BudgetPolicy policy = budgets.getIfAvailable();
            if (policy == null) {
                return Evaluation.deny(DenyReason.POLICY_UNAVAILABLE);
            }
            boolean exhausted;
            if (memo != null) {
                if (memo.budgetExhausted == null) {
                    memo.budgetExhausted = policy.exhausted(request.userId(), request.projectId());
                }
                exhausted = memo.budgetExhausted;
            } else {
                exhausted = policy.exhausted(request.userId(), request.projectId());
            }
            if (exhausted) {
                return Evaluation.deny(DenyReason.BUDGET_EXHAUSTED);
            }
        }
        // 10. Destructive-operation authorization
        if (spec.destructive() && (memo == null || !memo.skipDestructiveAuthorization)) {
            DestructiveAuthorizationPolicy policy = destructive.getIfAvailable();
            if (policy == null) {
                return Evaluation.deny(DenyReason.POLICY_UNAVAILABLE);
            }
            if (!policy.authorized(request.userId(), request.projectId(), request.operation(), targetOf(request))) {
                return Evaluation.deny(DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);
            }
        }
        return new Evaluation(null, adminNonMember);
    }
}
