package com.aisep.identity.api;

import java.util.Optional;
import java.util.UUID;

/** Creating and reading user accounts. Administration endpoints build on this (M2). */
public interface UserAccounts {

    UserSummary create(NewUser user);

    Optional<UserSummary> find(UUID userId);

    /** The listed users that exist, keyed by ID. */
    java.util.Map<UUID, UserSummary> findAll(java.util.Collection<UUID> userIds);

    /** Active users whose username, e-mail or display name contains the text (for member pickers). */
    java.util.List<UserSummary> searchActive(String text, int limit);

    /** Number of active administrators; the last one is protected (FR-USR-011). */
    long countActiveAdmins();

    /** Account figures for the administrator dashboard (M17). */
    record Statistics(long active, long disabled, long locked, long admins, long withoutMfa, long signedInLast24h) {}

    Statistics statistics();

    /** Active administrators (notification recipients for platform events, M17). */
    java.util.List<UserSummary> activeAdmins();
}
