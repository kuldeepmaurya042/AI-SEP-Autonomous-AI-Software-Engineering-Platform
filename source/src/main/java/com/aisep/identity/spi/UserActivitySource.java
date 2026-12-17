package com.aisep.identity.spi;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Contributes one section of the admin's view of a user's activity (FR-USR-010): projects,
 * approvals and AI usage come from the modules that own them, as they are added.
 */
public interface UserActivitySource {

    record Item(Instant at, String summary, @Nullable UUID projectId, @Nullable String reference) {}

    /** Stable key of the section, e.g. {@code projects}. */
    String key();

    /** Heading shown to the administrator. */
    String label();

    /** The user's most recent items in this section, newest first. */
    List<Item> recent(UUID userId, int limit);
}
