package com.aisep.identity.spi;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Verifies a user's primary credentials (FR-AUTH-016). v1 ships only the local password provider;
 * OIDC, SAML or LDAP can be added as further implementations without changing session handling,
 * rate limiting, MFA or auditing, which stay in the authentication service.
 */
public interface IdentityProvider {

    /** Stable identifier recorded in the audit trail, e.g. {@code local}. */
    String id();

    /**
     * Verifies the credentials. Implementations must take the same time for unknown and known
     * accounts and must never reveal which check failed to the caller's client.
     */
    Verification verify(String login, String secret);

    /** Outcome of a verification. */
    sealed interface Verification {

        /** The credentials are valid for this local user. */
        record Verified(UUID userId) implements Verification {}

        /**
         * The credentials are rejected. {@code userId} is set when the account is known (for the
         * audit trail only); {@code lockedNow} is true when this failure locked the account.
         */
        record Rejected(Reason reason, @Nullable UUID userId, boolean lockedNow) implements Verification {}
    }

    /** Why a verification failed; recorded in the audit trail, never sent to the client. */
    enum Reason {
        UNKNOWN_ACCOUNT,
        ACCOUNT_DISABLED,
        ACCOUNT_LOCKED,
        WRONG_PASSWORD
    }
}
