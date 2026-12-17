package com.aisep.identity.api;

import java.util.UUID;

/** Ends sessions of a user, for example after deactivation or a password change (FR-USR-006). */
public interface SessionRevoker {

    /** Deletes every session of the user. Returns the number deleted. */
    int revokeAll(UUID userId);

    /** Deletes every session of the user except the given one. */
    int revokeAllExcept(UUID userId, String keepSessionId);
}
