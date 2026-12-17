package com.aisep.identity.api;

import java.io.Serial;
import java.io.Serializable;
import java.util.UUID;
import org.springframework.security.core.AuthenticatedPrincipal;

/**
 * The authenticated user as stored in the session. Its name is the user ID, so sessions can be
 * found and revoked per user even if the username changes (FR-USR-006).
 */
public record AisepPrincipal(UUID userId, String username, Role role, SessionState state)
        implements AuthenticatedPrincipal, Serializable {

    @Serial private static final long serialVersionUID = 1L;

    @Override
    public String getName() {
        return userId.toString();
    }

    public AisepPrincipal withState(SessionState newState) {
        return new AisepPrincipal(userId, username, role, newState);
    }

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}
