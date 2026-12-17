package com.aisep.approval.application;

import com.aisep.access.api.Operation;
import com.aisep.access.spi.DestructiveAuthorizationPolicy;
import com.aisep.approval.infrastructure.JdbcApprovalStore;
import com.aisep.approval.infrastructure.JdbcApprovalStore.AuthorizationRow;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Destructive-operation authorizations (BR-20, FR-APR-009): requested for one operation and target,
 * approved by the Owner or an administrator, valid for a configurable time (default 24 h), and used
 * at most once. Answers step 10 of the access decision.
 */
@Service
public class DestructiveAuthorizationService implements DestructiveAuthorizationPolicy {

    /** An authorization as shown to users; {@code status} includes EXPIRED for lapsed approvals. */
    public record AuthorizationView(UUID id, UUID projectId, String operation, String target, String reason,
            UUID requestedBy, Instant requestedAt, String status, @Nullable UUID approvedBy, @Nullable Instant approvedAt,
            @Nullable Instant expiresAt, @Nullable Instant usedAt) {}

    private final JdbcApprovalStore store;
    private final ApprovalProperties properties;
    private final AuditRecorder audit;
    private final Clock clock;

    DestructiveAuthorizationService(JdbcApprovalStore store, ApprovalProperties properties, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public AuthorizationView request(UUID actorId, UUID projectId, Operation operation, @Nullable String target, String reason) {
        if (!operation.spec().destructive() || !operation.spec().projectScoped()) {
            throw new Errors.BadRequest("NOT_DESTRUCTIVE", operation + " does not need a destructive-operation authorization.");
        }
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.isEmpty() || cleanReason.length() > 2000) {
            throw new Errors.BadRequest("REASON_REQUIRED", "Give a reason of up to 2000 characters.");
        }
        String cleanTarget = target == null || target.isBlank() ? projectId.toString() : target.trim();
        if (cleanTarget.length() > 500) {
            throw new Errors.BadRequest("TARGET_TOO_LONG", "The target is too long.");
        }
        UUID id = Ids.newId();
        store.insertAuthorization(id, projectId, operation.name(), cleanTarget, cleanReason, actorId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "DESTRUCTIVE_AUTHORIZATION_REQUESTED", projectId,
                Map.of("authorizationId", id.toString(), "operation", operation.name(), "target", cleanTarget),
                AuditEvent.Outcome.SUCCESS));
        return view(store.lockAuthorization(id).orElseThrow());
    }

    @Transactional
    public AuthorizationView decide(UUID actorId, UUID authorizationId, boolean approve) {
        AuthorizationRow row = store.lockAuthorization(authorizationId)
                .orElseThrow(() -> new Errors.NotFound("The authorization"));
        if (!"REQUESTED".equals(row.status())) {
            throw new Errors.Conflict("ALREADY_DECIDED", "This authorization request is no longer open.");
        }
        Instant now = clock.instant();
        Instant expires = now.plus(properties.destructiveTtl());
        store.decideAuthorization(row.id(), approve, actorId, now, expires);
        Map<String, Object> target = new HashMap<>();
        target.put("authorizationId", row.id().toString());
        target.put("operation", row.operation());
        target.put("target", row.target());
        target.put("requestedBy", row.requestedBy().toString());
        if (approve) {
            target.put("expiresAt", expires.toString());
        }
        audit.record(AuditEvent.byUser(actorId, approve ? "DESTRUCTIVE_AUTHORIZATION_APPROVED" : "DESTRUCTIVE_AUTHORIZATION_REJECTED",
                row.projectId(), target, AuditEvent.Outcome.SUCCESS));
        return view(store.lockAuthorization(row.id()).orElseThrow());
    }

    @Transactional(readOnly = true)
    public List<AuthorizationView> list(UUID projectId) {
        return store.authorizations(projectId).stream().map(this::view).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean authorized(UUID userId, @Nullable UUID projectId, Operation operation, @Nullable String target) {
        return projectId != null && target != null
                && store.authorized(userId, projectId, operation.name(), target, clock.instant());
    }

    @Override
    @Transactional
    public boolean consume(UUID userId, @Nullable UUID projectId, Operation operation, @Nullable String target) {
        if (projectId == null || target == null) {
            return false;
        }
        Optional<UUID> used = store.consume(userId, projectId, operation.name(), target, clock.instant());
        used.ifPresent(id -> audit.record(AuditEvent.byUser(userId, "DESTRUCTIVE_AUTHORIZATION_USED", projectId,
                Map.of("authorizationId", id.toString(), "operation", operation.name(), "target", target),
                AuditEvent.Outcome.SUCCESS)));
        return used.isPresent();
    }

    private AuthorizationView view(AuthorizationRow r) {
        String status = "APPROVED".equals(r.status()) && r.expiresAt() != null && !r.expiresAt().isAfter(clock.instant())
                ? "EXPIRED" : r.status();
        return new AuthorizationView(r.id(), r.projectId(), r.operation(), r.target(), r.reason(), r.requestedBy(),
                r.requestedAt(), status, r.approvedBy(), r.approvedAt(), r.expiresAt(), r.usedAt());
    }
}
