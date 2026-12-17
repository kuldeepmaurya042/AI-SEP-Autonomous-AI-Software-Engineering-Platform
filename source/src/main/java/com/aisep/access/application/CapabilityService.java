package com.aisep.access.application;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.infrastructure.JdbcCapabilityStore;
import com.aisep.access.spi.SubjectDirectory;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.shared.Errors;
import java.time.Clock;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Grants and revokes agent capabilities (FR-PRM-001..003). Each change is audited with actor,
 * target, capability, old and new value and reason. After a revocation commits, the requester's
 * running jobs re-check their authorization at once and stop with {@code CANCELLED_PERMISSION}
 * if it no longer holds (BR-05, SDD 5.5).
 */
@Service
class CapabilityService implements Capabilities {

    static final int MAX_REASON = 500;

    private final JdbcCapabilityStore store;
    private final SubjectDirectory subjects;
    private final AuditRecorder audit;
    private final JobScheduler jobs;
    private final Clock clock;

    CapabilityService(JdbcCapabilityStore store, SubjectDirectory subjects, AuditRecorder audit, JobScheduler jobs, Clock clock) {
        this.store = store;
        this.subjects = subjects;
        this.audit = audit;
        this.jobs = jobs;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Grant> grantsOf(UUID userId) {
        return store.grantsOf(userId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Set<Capability>> capabilitiesOf(Collection<UUID> userIds) {
        return store.capabilitiesOf(userIds);
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> holders(Capability capability) {
        return store.holders(capability);
    }

    @Override
    @Transactional
    public boolean grant(UUID actorId, UUID userId, Capability capability, @Nullable String reason) {
        requireAdministrator(actorId);
        requireUser(userId);
        String cleanReason = reason == null || reason.isBlank() ? null : checkReason(reason);
        if (!store.insert(userId, capability, actorId, clock.instant())) {
            return false;
        }
        audit.record(AuditEvent.byUser(actorId, "CAPABILITY_GRANTED", null,
                details(userId, capability, false, true, cleanReason), AuditEvent.Outcome.SUCCESS));
        return true;
    }

    @Override
    @Transactional
    public boolean revoke(UUID actorId, UUID userId, Capability capability, String reason) {
        requireAdministrator(actorId);
        requireUser(userId);
        if (reason == null || reason.isBlank()) {
            throw new Errors.BadRequest("REASON_REQUIRED", "A reason is required to revoke a capability.");
        }
        String cleanReason = checkReason(reason);
        if (!store.delete(userId, capability)) {
            return false;
        }
        audit.record(AuditEvent.byUser(actorId, "CAPABILITY_REVOKED", null,
                details(userId, capability, true, false, cleanReason), AuditEvent.Outcome.SUCCESS));
        afterCommit(() -> jobs.recheckAuthorization(userId));
        return true;
    }

    /** BR-02: only an active administrator grants or revokes capabilities, whatever path calls this. */
    private void requireAdministrator(UUID actorId) {
        boolean admin = subjects.find(actorId).map(s -> s.admin() && s.active() && !s.locked()).orElse(false);
        if (!admin) {
            throw new Errors.Forbidden();
        }
    }

    private void requireUser(UUID userId) {
        if (subjects.find(userId).isEmpty()) {
            throw new Errors.NotFound("The user");
        }
    }

    private static String checkReason(String reason) {
        String trimmed = reason.trim();
        if (trimmed.length() > MAX_REASON) {
            throw new Errors.BadRequest("REASON_TOO_LONG", "Keep the reason under " + MAX_REASON + " characters.");
        }
        return trimmed;
    }

    private static Map<String, Object> details(UUID userId, Capability capability, boolean oldValue, boolean newValue,
            @Nullable String reason) {
        Map<String, Object> target = new HashMap<>();
        target.put("userId", userId.toString());
        target.put("capability", capability.permissionFlag());
        target.put("oldValue", oldValue);
        target.put("newValue", newValue);
        if (reason != null) {
            target.put("reason", reason);
        }
        return target;
    }

    static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
