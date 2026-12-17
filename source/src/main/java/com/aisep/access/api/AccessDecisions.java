package com.aisep.access.api;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The single place that answers authorization questions (SDD 5.4). Every answer is computed from
 * fresh database reads and must not be cached beyond one step (BR-04).
 */
public interface AccessDecisions {

    /** Evaluates the request; a denial is audited. */
    AccessDecision decide(AccessRequest request);

    /**
     * Evaluates without auditing, to tell the UI which actions to offer (FR-PRM-006). Never use
     * it to authorize an action: the action itself must go through {@link #decide}.
     */
    boolean wouldAllow(AccessRequest request);

    /**
     * The subset of {@code operations} the user could perform now in the project (or at application
     * level when {@code projectId} is null), without auditing; for the UI only (FR-PRM-006). A
     * destructive operation is included when every check except its authorization passes, because
     * obtaining the authorization is part of performing it.
     */
    Set<Operation> allowedOperations(UUID userId, @Nullable UUID projectId, Collection<Operation> operations);

    /**
     * For each of the operations the user may not perform, a short reason the UI shows next to the
     * disabled action (NFR-USE-02): the missing capability, project role, cloud AI opt-in or budget,
     * or the project state. Not audited; for the UI only.
     */
    java.util.Map<Operation, String> unavailableOperations(UUID userId, @Nullable UUID projectId, Collection<Operation> operations);

    /**
     * Consumes the destructive-operation authorization that allowed {@code request} (BR-20). The
     * caller performs the operation only when this returns true, in the same transaction.
     */
    boolean consumeDestructiveAuthorization(AccessRequest request);

    /** Like {@link #decide}, but throws {@link AccessDenied} on denial. */
    default void require(AccessRequest request) {
        if (decide(request) instanceof AccessDecision.Deny deny) {
            throw new AccessDenied(deny.reason());
        }
    }
}
