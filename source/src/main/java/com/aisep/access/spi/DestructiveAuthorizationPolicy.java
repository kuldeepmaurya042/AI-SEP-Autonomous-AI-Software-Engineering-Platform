package com.aisep.access.spi;

import com.aisep.access.api.Operation;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Destructive-operation authorizations (SRS 4.4 step 10, BR-20), implemented by the approval module. */
public interface DestructiveAuthorizationPolicy {

    /** True when a matching, unexpired, unused authorization exists for this user, project, operation and target. */
    boolean authorized(UUID userId, @Nullable UUID projectId, Operation operation, @Nullable String target);

    /**
     * Marks one matching authorization as used, so it cannot be used twice (FR-APR-009). Returns
     * false when none is available. Called by the code that performs the operation, after the
     * access decision allowed it and in the same transaction as the operation.
     */
    default boolean consume(UUID userId, @Nullable UUID projectId, Operation operation, @Nullable String target) {
        return false;
    }
}
