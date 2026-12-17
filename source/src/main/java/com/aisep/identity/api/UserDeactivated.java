package com.aisep.identity.api;

import java.util.UUID;

/**
 * Published (transactionally, through the Modulith event registry) when an administrator
 * deactivates an account. The project module freezes projects the user owns (FR-PRJ-007, BR-14).
 */
public record UserDeactivated(UUID userId, UUID actorId) {}
