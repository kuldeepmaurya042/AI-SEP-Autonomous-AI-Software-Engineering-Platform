package com.aisep.access.spi;

import java.util.Optional;
import java.util.UUID;

/**
 * Maps a resource ID to its project on the server, so a client can never choose the project a
 * check runs against (SEC-02). Each module registers one per resource type it owns.
 */
public interface ProjectResolver {

    /** The resource type named in {@code @RequiresAccess(resourceType = ...)}, e.g. {@code requirement}. */
    String resourceType();

    /** The owning project, or empty when the resource does not exist. */
    Optional<UUID> projectOf(String resourceId);
}
