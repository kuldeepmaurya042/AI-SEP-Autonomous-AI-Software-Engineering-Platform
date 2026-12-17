package com.aisep.identity.api;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Read model of a user account; never contains credentials. */
public record UserSummary(
        UUID id,
        String username,
        String email,
        String displayName,
        Role role,
        UserStatus status,
        boolean mfaEnabled,
        boolean mfaRequired,
        boolean mustChangePassword,
        boolean adminLocked,
        @Nullable Instant lockedUntil,
        @Nullable Instant lastLoginAt,
        Instant createdAt,
        long version) {}
