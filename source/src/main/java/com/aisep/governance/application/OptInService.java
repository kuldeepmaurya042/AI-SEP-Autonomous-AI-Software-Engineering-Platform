package com.aisep.governance.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.spi.OptInPolicy;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.governance.api.ContentGate;
import com.aisep.governance.infrastructure.JdbcGovernanceStore;
import com.aisep.governance.infrastructure.JdbcGovernanceStore.DisclosureRow;
import com.aisep.governance.infrastructure.JdbcGovernanceStore.OptInRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cloud AI opt-in (FR-AIG-001..006). New projects have no opt-in (disabled for both scopes). The
 * Owner requests a scope after reading the current disclosure; an administrator approves or rejects
 * after viewing the same disclosure version, and may revoke at any time. Approval is the explicit
 * authorization BR-20 requires for enabling cloud AI processing. Every change is audited with the
 * disclosure version.
 */
@Service
public class OptInService implements OptInPolicy, ContentGate {

    /** Status of one scope for a project; {@code status} is NONE when never requested. */
    public record ScopeStatus(ContentScope scope, String status, @Nullable UUID optInId, @Nullable Integer disclosureVersion,
            @Nullable UUID requestedBy, java.time.@Nullable Instant requestedAt, @Nullable UUID decidedBy,
            java.time.@Nullable Instant decidedAt, @Nullable String comment) {}

    public record Disclosure(int version, String text, String providerMode, java.time.Instant publishedAt) {
        static Disclosure of(DisclosureRow r) {
            return new Disclosure(r.version(), r.text(), r.providerMode(), r.publishedAt());
        }
    }

    private final JdbcGovernanceStore store;
    private final AuditRecorder audit;
    private final Clock clock;

    OptInService(JdbcGovernanceStore store, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.audit = audit;
        this.clock = clock;
    }

    // Gate and policy (FR-AIG-004, BR-50) -------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public boolean covers(UUID projectId, Set<ContentScope> scopes) {
        return allows(projectId, scopes);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean allows(UUID projectId, Set<ContentScope> scopes) {
        if (scopes.isEmpty()) {
            return true;
        }
        return store.approvedCount(projectId, List.copyOf(scopes)) == scopes.size();
    }

    // Reading -----------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<ScopeStatus> status(UUID projectId) {
        Map<ContentScope, OptInRow> rows = new EnumMap<>(ContentScope.class);
        store.optIns(projectId).forEach(r -> rows.put(r.scope(), r));
        return java.util.Arrays.stream(ContentScope.values()).map(s -> {
            OptInRow r = rows.get(s);
            return r == null
                    ? new ScopeStatus(s, "NONE", null, null, null, null, null, null, null)
                    : new ScopeStatus(s, r.status(), r.id(), r.disclosureVersion(), r.requestedBy(), r.requestedAt(),
                            r.decidedBy(), r.decidedAt(), r.comment());
        }).toList();
    }

    @Transactional(readOnly = true)
    public Disclosure currentDisclosure() {
        return store.latestDisclosure().map(Disclosure::of)
                .orElseThrow(() -> new Errors.RuleViolation("NO_DISCLOSURE", "No disclosure has been published."));
    }

    @Transactional(readOnly = true)
    public Disclosure disclosure(int version) {
        return store.disclosure(version).map(Disclosure::of).orElseThrow(() -> new Errors.NotFound("The disclosure"));
    }

    @Transactional(readOnly = true)
    public List<Disclosure> disclosures() {
        return store.disclosures().stream().map(Disclosure::of).toList();
    }

    @Transactional(readOnly = true)
    public List<OptInRow> requests(@Nullable String status) {
        return store.byStatus(status, 500);
    }

    // Owner request (FR-AIG-002) -----------------------------------------------------------------------

    @Transactional
    public ScopeStatus request(UUID actorId, UUID projectId, ContentScope scope, int acknowledgedDisclosure) {
        int current = currentDisclosure().version();
        if (acknowledgedDisclosure != current) {
            throw new Errors.Conflict("DISCLOSURE_CHANGED", "A newer disclosure was published. Read it before requesting.");
        }
        store.lockOptIn(projectId, scope).ifPresent(r -> {
            if ("REQUESTED".equals(r.status()) || "APPROVED".equals(r.status())) {
                throw new Errors.Conflict("ALREADY_" + r.status(), "This scope is already " + r.status().toLowerCase() + ".");
            }
        });
        store.upsertRequest(Ids.newId(), projectId, scope, current, actorId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "OPTIN_REQUESTED", projectId,
                Map.of("scope", scope.name(), "disclosureVersion", current), AuditEvent.Outcome.SUCCESS));
        return status(projectId).stream().filter(s -> s.scope() == scope).findFirst().orElseThrow();
    }

    // Administrator decisions (FR-AIG-003, -005) ----------------------------------------------------------

    @Transactional
    public ScopeStatus approve(UUID actorId, UUID optInId, int viewedDisclosure, @Nullable String comment) {
        OptInRow r = store.lockOptIn(optInId).orElseThrow(() -> new Errors.NotFound("The opt-in request"));
        requireStatus(r, "REQUESTED");
        if (viewedDisclosure != r.disclosureVersion()) {
            throw new Errors.Conflict("DISCLOSURE_MISMATCH",
                    "Review disclosure version " + r.disclosureVersion() + ", which the Owner accepted, before approving.");
        }
        return decide(actorId, r, "APPROVED", clean(comment), "OPTIN_APPROVED");
    }

    @Transactional
    public ScopeStatus reject(UUID actorId, UUID optInId, String comment) {
        OptInRow r = store.lockOptIn(optInId).orElseThrow(() -> new Errors.NotFound("The opt-in request"));
        requireStatus(r, "REQUESTED");
        return decide(actorId, r, "REJECTED", required(comment), "OPTIN_REJECTED");
    }

    @Transactional
    public ScopeStatus revoke(UUID actorId, UUID optInId, String comment) {
        OptInRow r = store.lockOptIn(optInId).orElseThrow(() -> new Errors.NotFound("The opt-in"));
        requireStatus(r, "APPROVED");
        return decide(actorId, r, "REVOKED", required(comment), "OPTIN_REVOKED");
    }

    // Disclosures (FR-AIG-006) -------------------------------------------------------------------------

    @Transactional
    public Disclosure publish(UUID actorId, String text, String providerMode) {
        String t = text == null ? "" : text.trim();
        String m = providerMode == null ? "" : providerMode.trim();
        if (t.isEmpty() || t.length() > 20000 || m.isEmpty() || m.length() > 200) {
            throw new Errors.BadRequest("DISCLOSURE_INVALID", "Give the disclosure text (up to 20000 characters) and the provider mode.");
        }
        int version = store.publish(t, m, actorId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "DISCLOSURE_PUBLISHED", null,
                Map.of("version", version, "providerMode", m), AuditEvent.Outcome.SUCCESS));
        return disclosure(version);
    }

    private ScopeStatus decide(UUID actorId, OptInRow r, String status, @Nullable String comment, String event) {
        store.decide(r.id(), status, actorId, clock.instant(), comment);
        Map<String, Object> target = new HashMap<>();
        target.put("scope", r.scope().name());
        target.put("disclosureVersion", r.disclosureVersion());
        target.put("requestedBy", r.requestedBy().toString());
        if (comment != null) {
            target.put("comment", comment);
        }
        audit.record(AuditEvent.byUser(actorId, event, r.projectId(), target, AuditEvent.Outcome.SUCCESS));
        return status(r.projectId()).stream().filter(s -> s.scope() == r.scope()).findFirst().orElseThrow();
    }

    private static void requireStatus(OptInRow r, String expected) {
        if (!expected.equals(r.status())) {
            throw new Errors.Conflict("WRONG_STATUS", "The opt-in is " + r.status().toLowerCase() + ".");
        }
    }

    private static @Nullable String clean(@Nullable String comment) {
        if (comment == null || comment.isBlank()) {
            return null;
        }
        if (comment.length() > 2000) {
            throw new Errors.BadRequest("COMMENT_TOO_LONG", "Keep the comment under 2000 characters.");
        }
        return comment.trim();
    }

    private static String required(String comment) {
        String c = clean(comment);
        if (c == null) {
            throw new Errors.BadRequest("REASON_REQUIRED", "Give a reason.");
        }
        return c;
    }
}
