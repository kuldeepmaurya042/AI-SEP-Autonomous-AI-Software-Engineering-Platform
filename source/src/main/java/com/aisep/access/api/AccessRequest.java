package com.aisep.access.api;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One "may this user do this now?" question (SDD 5.4).
 *
 * @param userId the requesting user; for jobs, {@code requested_by}
 * @param operation what is attempted
 * @param projectId the project, resolved server-side (SEC-02); required for project operations
 * @param contentScopes content scopes the step will send to the AI provider (opt-in check)
 * @param destructiveTarget the target of a destructive operation, matched against its authorization
 */
public record AccessRequest(
        UUID userId,
        Operation operation,
        @Nullable UUID projectId,
        Set<ContentScope> contentScopes,
        @Nullable String destructiveTarget) {

    public AccessRequest {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(operation, "operation");
        contentScopes = Set.copyOf(contentScopes);
    }

    public static AccessRequest of(UUID userId, Operation operation) {
        return new AccessRequest(userId, operation, null, Set.of(), null);
    }

    public static AccessRequest of(UUID userId, Operation operation, @Nullable UUID projectId) {
        return new AccessRequest(userId, operation, projectId, Set.of(), null);
    }

    public AccessRequest withContent(Set<ContentScope> scopes) {
        return new AccessRequest(userId, operation, projectId, scopes, destructiveTarget);
    }

    public AccessRequest withTarget(@Nullable String target) {
        return new AccessRequest(userId, operation, projectId, contentScopes, target);
    }
}
