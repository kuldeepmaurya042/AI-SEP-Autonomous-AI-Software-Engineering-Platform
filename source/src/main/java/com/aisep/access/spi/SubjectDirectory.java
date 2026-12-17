package com.aisep.access.spi;

import java.util.Optional;
import java.util.UUID;

/**
 * Current account state of a user, read fresh for every decision (SRS 4.4 steps 2–3). Implemented
 * by the identity module, which keeps the access module free of a dependency on it.
 */
public interface SubjectDirectory {

    record Subject(UUID userId, boolean admin, boolean active, boolean locked) {}

    Optional<Subject> find(UUID userId);
}
