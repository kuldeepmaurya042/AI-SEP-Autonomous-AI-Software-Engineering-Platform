package com.aisep.access.api;

import java.util.EnumSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What an {@link Operation} requires (SDD 5.3). Built fluently in the catalogue, for example
 * {@code project(CONTRIBUTOR).capability(DEVELOPER).cloud(SOURCE_CODE)}.
 *
 * @param audience who may attempt it at all
 * @param projectScoped true when the operation acts on one project, which must be resolved server-side
 * @param minProjectRole least privileged project role allowed, for project operations
 * @param adminAccess what a non-member administrator may do
 * @param capabilities agent capabilities of which the user must hold at least one; empty = none needed
 * @param cloudScope content scope sent to the cloud AI provider, or null when the operation makes no AI call
 * @param destructive true when a matching destructive-operation authorization is needed (BR-20)
 */
public record OperationSpec(
        Audience audience,
        boolean projectScoped,
        @Nullable ProjectRole minProjectRole,
        AdminAccess adminAccess,
        Set<Capability> capabilities,
        @Nullable ContentScope cloudScope,
        boolean destructive) {

    public OperationSpec {
        capabilities = capabilities.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(capabilities));
        boolean adminProject = projectScoped && audience == Audience.ADMIN;
        if (!adminProject && projectScoped != (minProjectRole != null)) {
            throw new IllegalArgumentException("project operations need a minimum project role, others none");
        }
        if (adminProject && (minProjectRole != null || adminAccess != AdminAccess.ACT)) {
            throw new IllegalArgumentException("administrator-only project operations take no project role");
        }
        if (projectScoped && audience != Audience.USER && audience != Audience.ADMIN) {
            throw new IllegalArgumentException("project operations are for signed-in users");
        }
    }

    public static OperationSpec publicAccess() {
        return new OperationSpec(Audience.PUBLIC, false, null, AdminAccess.NONE, Set.of(), null, false);
    }

    public static OperationSpec self() {
        return new OperationSpec(Audience.SELF, false, null, AdminAccess.NONE, Set.of(), null, false);
    }

    public static OperationSpec user() {
        return new OperationSpec(Audience.USER, false, null, AdminAccess.NONE, Set.of(), null, false);
    }

    public static OperationSpec admin() {
        return new OperationSpec(Audience.ADMIN, false, null, AdminAccess.NONE, Set.of(), null, false);
    }

    public static OperationSpec project(ProjectRole minimum) {
        return new OperationSpec(Audience.USER, true, minimum, AdminAccess.NONE, Set.of(), null, false);
    }

    /** A project operation only administrators may perform, member or not (e.g. hard delete). */
    public static OperationSpec adminProject() {
        return new OperationSpec(Audience.ADMIN, true, null, AdminAccess.ACT, Set.of(), null, false);
    }

    public OperationSpec capability(Capability first, Capability... more) {
        EnumSet<Capability> set = EnumSet.of(first, more);
        return new OperationSpec(audience, projectScoped, minProjectRole, adminAccess, set, cloudScope, destructive);
    }

    public OperationSpec cloud(ContentScope scope) {
        return new OperationSpec(audience, projectScoped, minProjectRole, adminAccess, capabilities, scope, destructive);
    }

    public OperationSpec destructiveOperation() {
        return new OperationSpec(audience, projectScoped, minProjectRole, adminAccess, capabilities, cloudScope, true);
    }

    public OperationSpec adminMay(AdminAccess access) {
        return new OperationSpec(audience, projectScoped, minProjectRole, access, capabilities, cloudScope, destructive);
    }
}
