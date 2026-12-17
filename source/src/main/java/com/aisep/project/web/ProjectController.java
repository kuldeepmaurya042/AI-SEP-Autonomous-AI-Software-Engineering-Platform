package com.aisep.project.web;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.Operation;
import com.aisep.access.api.ProjectRole;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.OptInPolicy;
import com.aisep.identity.api.AisepPrincipal;
import com.aisep.identity.api.CurrentUser;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.AutonomyMode;
import com.aisep.project.api.ProjectState;
import com.aisep.project.api.RepositoryMode;
import com.aisep.project.api.Stage;
import com.aisep.project.application.ProjectService.Project;
import com.aisep.project.application.ProjectService;
import com.aisep.project.infrastructure.JdbcProjectStore.ProjectRow;
import com.aisep.shared.AisepException;
import com.aisep.shared.Errors;
import com.aisep.shared.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Project API (SDD 13.2 "Projects", "Members and ownership"). The project is always taken from the
 * path and checked by the access interceptor before any of these methods runs (SEC-02, FR-PRJ-004).
 */
@RestController
class ProjectController {

    private static final Pattern IF_MATCH = Pattern.compile("^(?:W/)?\"(\\d+)\"$");

    record SettingsView(List<String> targetScope, List<String> buildCommands, List<String> testCommands, int cycleLimit,
            long version) {
        static SettingsView of(ProjectService.Settings s) {
            return new SettingsView(s.targetScope().stream().sorted().map(Stage::name).toList(), s.buildCommands(),
                    s.testCommands(), s.cycleLimit(), s.version());
        }
    }

    record AiAvailability(boolean available, @Nullable String reason) {}

    record ProjectListItem(UUID id, String key, String name, String state, String autonomyMode, String ownerName,
            @Nullable String myRole, Instant updatedAt) {}

    record ProjectView(UUID id, String key, String name, String description, String state, @Nullable String previousState,
            String autonomyMode, String repositoryMode, UUID ownerId, String ownerName, @Nullable Instant archivedAt,
            Instant createdAt, Instant updatedAt, long version, SettingsView settings, @Nullable String myRole,
            List<String> allowedOperations, Map<String, String> unavailableOperations, AiAvailability ai,
            ProjectService.@Nullable Transfer pendingTransfer) {}

    record CreateProjectRequest(@NotBlank @Size(max = 120) String name, @Nullable @Size(max = 4000) String description,
            @Nullable @Size(max = 10) String key, @NotNull AutonomyMode autonomyMode, @Nullable @Size(max = 20) Set<Stage> targetScope,
            @NotNull RepositoryMode repositoryMode) {}

    record UpdateProjectRequest(@Nullable @Size(max = 120) String name, @Nullable @Size(max = 4000) String description,
            @Nullable AutonomyMode autonomyMode, @Nullable RepositoryMode repositoryMode) {}

    record SettingsRequest(@NotNull @Size(max = 50) Set<Stage> targetScope, @Nullable @Size(max = 50) List<@Size(max = 2000) String> buildCommands,
            @Nullable @Size(max = 50) List<@Size(max = 2000) String> testCommands, @NotNull Integer cycleLimit) {}

    record AddMemberRequest(@NotNull UUID userId, @NotNull ProjectRole role) {}

    record ChangeRoleRequest(@NotNull ProjectRole role) {}

    record TransferRequest(@NotNull UUID toUser) {}

    record ReassignRequest(@NotNull UUID newOwner, @NotBlank @Size(max = 1000) String justification) {}

    private final ProjectService projects;
    private final AccessDecisions decisions;
    private final UserAccounts users;
    private final ObjectProvider<OptInPolicy> optIns;

    ProjectController(ProjectService projects, AccessDecisions decisions, UserAccounts users, ObjectProvider<OptInPolicy> optIns) {
        this.projects = projects;
        this.decisions = decisions;
        this.users = users;
        this.optIns = optIns;
    }

    // Projects -------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects")
    @RequiresAccess(Operation.PROJECT_LIST)
    PageResult<ProjectListItem> list(@RequestParam(required = false) @Nullable String q,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        AisepPrincipal me = CurrentUser.require();
        PageResult<ProjectRow> rows = projects.list(me.userId(), me.role() == Role.ADMIN, q, includeArchived,
                Math.max(0, page), PageResult.clampSize(size));
        Map<UUID, ProjectRole> roles = projects.rolesOf(me.userId());
        Map<UUID, UserSummary> owners = users.findAll(rows.items().stream().map(ProjectRow::ownerId).toList());
        List<ProjectListItem> items = rows.items().stream().map(p -> new ProjectListItem(p.id(), p.key(), p.name(),
                p.state().name(), p.autonomyMode().name(), owners.containsKey(p.ownerId()) ? owners.get(p.ownerId()).displayName() : "?",
                roles.containsKey(p.id()) ? roles.get(p.id()).name() : null, p.updatedAt())).toList();
        return new PageResult<>(items, rows.page(), rows.size(), rows.total());
    }

    @PostMapping("/api/v1/projects")
    @RequiresAccess(Operation.PROJECT_CREATE)
    ResponseEntity<ProjectView> create(@Valid @RequestBody CreateProjectRequest body) {
        Project created = projects.create(me(), new ProjectService.CreateCommand(body.name(), body.description(), body.key(),
                body.autonomyMode(), body.targetScope(), body.repositoryMode()));
        ProjectView view = view(created);
        return ResponseEntity.status(HttpStatus.CREATED).eTag(etag(view.version())).body(view);
    }

    @GetMapping("/api/v1/projects/{id}")
    @RequiresAccess(value = Operation.PROJECT_READ, projectIdParam = "id")
    ResponseEntity<ProjectView> get(@PathVariable UUID id) {
        ProjectView view = view(projects.get(id));
        return ResponseEntity.ok().eTag(etag(view.version())).body(view);
    }

    @PatchMapping("/api/v1/projects/{id}")
    @RequiresAccess(value = Operation.PROJECT_UPDATE, projectIdParam = "id")
    ResponseEntity<ProjectView> update(@PathVariable UUID id,
            @RequestHeader(name = "If-Match", required = false) @Nullable String ifMatch,
            @Valid @RequestBody UpdateProjectRequest body) {
        ProjectView view = view(projects.update(me(), id, version(ifMatch), new ProjectService.UpdateCommand(body.name(),
                body.description(), body.autonomyMode(), body.repositoryMode())));
        return ResponseEntity.ok().eTag(etag(view.version())).body(view);
    }

    @GetMapping("/api/v1/projects/{id}/settings")
    @RequiresAccess(value = Operation.PROJECT_READ, projectIdParam = "id")
    ResponseEntity<SettingsView> settings(@PathVariable UUID id) {
        SettingsView view = SettingsView.of(projects.get(id).settings());
        return ResponseEntity.ok().eTag(etag(view.version())).body(view);
    }

    @PutMapping("/api/v1/projects/{id}/settings")
    @RequiresAccess(value = Operation.PROJECT_SETTINGS_UPDATE, projectIdParam = "id")
    ResponseEntity<SettingsView> updateSettings(@PathVariable UUID id,
            @RequestHeader(name = "If-Match", required = false) @Nullable String ifMatch,
            @Valid @RequestBody SettingsRequest body) {
        SettingsView view = SettingsView.of(projects.updateSettings(me(), id, version(ifMatch),
                new ProjectService.SettingsCommand(body.targetScope(),
                        body.buildCommands() == null ? List.of() : body.buildCommands(),
                        body.testCommands() == null ? List.of() : body.testCommands(), body.cycleLimit())));
        return ResponseEntity.ok().eTag(etag(view.version())).body(view);
    }

    @PostMapping("/api/v1/projects/{id}/archive")
    @RequiresAccess(value = Operation.PROJECT_ARCHIVE, projectIdParam = "id")
    ProjectView archive(@PathVariable UUID id) {
        return view(projects.archive(me(), id));
    }

    @PostMapping("/api/v1/projects/{id}/restore")
    @RequiresAccess(value = Operation.PROJECT_RESTORE, projectIdParam = "id")
    ProjectView restore(@PathVariable UUID id) {
        return view(projects.restore(me(), id));
    }

    @DeleteMapping("/api/v1/projects/{id}")
    @RequiresAccess(value = Operation.PROJECT_HARD_DELETE, projectIdParam = "id")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        projects.hardDelete(me(), id);
        return ResponseEntity.noContent().build();
    }

    // Members --------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/members")
    @RequiresAccess(value = Operation.MEMBER_READ, projectIdParam = "id")
    List<ProjectService.Member> members(@PathVariable UUID id) {
        return projects.members(id);
    }

    @PostMapping("/api/v1/projects/{id}/members")
    @RequiresAccess(value = Operation.MEMBER_MANAGE, projectIdParam = "id")
    ResponseEntity<ProjectService.Member> addMember(@PathVariable UUID id, @Valid @RequestBody AddMemberRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(projects.addMember(me(), id, body.userId(), body.role()));
    }

    @PatchMapping("/api/v1/projects/{id}/members/{userId}")
    @RequiresAccess(value = Operation.MEMBER_MANAGE, projectIdParam = "id")
    ProjectService.Member changeRole(@PathVariable UUID id, @PathVariable UUID userId,
            @Valid @RequestBody ChangeRoleRequest body) {
        return projects.changeMemberRole(me(), id, userId, body.role());
    }

    @DeleteMapping("/api/v1/projects/{id}/members/{userId}")
    @RequiresAccess(value = Operation.MEMBER_MANAGE, projectIdParam = "id")
    ResponseEntity<Void> removeMember(@PathVariable UUID id, @PathVariable UUID userId) {
        projects.removeMember(me(), id, userId);
        return ResponseEntity.noContent().build();
    }

    // Ownership ------------------------------------------------------------------------------

    @PostMapping("/api/v1/projects/{id}/ownership-transfers")
    @RequiresAccess(value = Operation.OWNERSHIP_TRANSFER_PROPOSE, projectIdParam = "id")
    ResponseEntity<ProjectService.Transfer> proposeTransfer(@PathVariable UUID id, @Valid @RequestBody TransferRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(projects.proposeTransfer(me(), id, body.toUser()));
    }

    @GetMapping("/api/v1/ownership-transfers/incoming")
    @RequiresAccess(Operation.OWNERSHIP_TRANSFER_DECIDE)
    List<ProjectService.Transfer> incoming() {
        return projects.incomingTransfers(me());
    }

    @PostMapping("/api/v1/ownership-transfers/{transferId}/accept")
    @RequiresAccess(Operation.OWNERSHIP_TRANSFER_DECIDE)
    ProjectService.Transfer accept(@PathVariable UUID transferId) {
        return projects.decideTransfer(me(), transferId, true);
    }

    @PostMapping("/api/v1/ownership-transfers/{transferId}/decline")
    @RequiresAccess(Operation.OWNERSHIP_TRANSFER_DECIDE)
    ProjectService.Transfer decline(@PathVariable UUID transferId) {
        return projects.decideTransfer(me(), transferId, false);
    }

    @PostMapping("/api/v1/admin/projects/{id}/owner")
    @RequiresAccess(value = Operation.OWNERSHIP_REASSIGN, projectIdParam = "id")
    ProjectView reassign(@PathVariable UUID id, @Valid @RequestBody ReassignRequest body) {
        return view(projects.reassignOwner(me(), id, body.newOwner(), body.justification()));
    }

    // Helpers --------------------------------------------------------------------------------

    private ProjectView view(Project project) {
        ProjectRow p = project.row();
        UUID me = me();
        Set<Operation> projectOps = EnumSet.noneOf(Operation.class);
        Arrays.stream(Operation.values()).filter(op -> op.spec().projectScoped()).forEach(projectOps::add);
        // One evaluation of every project operation: the unavailable ones carry their reason (NFR-USE-02),
        // the others are allowed (same rules as allowedOperations, which would evaluate them again).
        Map<Operation, String> denied = decisions.unavailableOperations(me, p.id(), projectOps);
        List<String> allowed = projectOps.stream().filter(op -> !denied.containsKey(op)).map(Operation::name).sorted().toList();
        // NFR-USE-02: why each other action is unavailable, shown next to the disabled control.
        Map<String, String> unavailable = new java.util.TreeMap<>();
        String stateReason = switch (p.state()) {
            case ARCHIVED -> "The project is archived; the Owner can restore it.";
            case FROZEN -> "The project is frozen until an administrator assigns a new Owner.";
            case PAUSED_BLOCKED -> "The project is paused because work is blocked; the Owner can resume it.";
            case PAUSED_BUDGET -> "The project is paused because its AI budget is used up.";
            default -> null;
        };
        denied.forEach((op, reason) -> unavailable.put(op.name(),
                stateReason != null && reason.startsWith("Not possible in the project's current state") ? stateReason : reason));
        String ownerName = users.find(p.ownerId()).map(UserSummary::displayName).orElse("?");
        ProjectRole myRole = projects.roleOf(p.id(), me).orElse(null);
        return new ProjectView(p.id(), p.key(), p.name(), p.description(), p.state().name(),
                p.previousState() == null ? null : p.previousState().name(), p.autonomyMode().name(),
                p.repositoryMode().name(), p.ownerId(), ownerName, p.archivedAt(), p.createdAt(), p.updatedAt(), p.version(),
                SettingsView.of(project.settings()), myRole == null ? null : myRole.name(), allowed, unavailable, ai(p),
                projects.pendingTransfer(p.id()).orElse(null));
    }

    /** FR-PRJ-010: AI actions are shown disabled with the reason when no opt-in covers them. */
    private AiAvailability ai(ProjectRow p) {
        if (p.state() == ProjectState.ARCHIVED) {
            return new AiAvailability(false, "The project is archived.");
        }
        if (p.state() == ProjectState.FROZEN) {
            return new AiAvailability(false, "The project is frozen until an administrator assigns a new Owner.");
        }
        OptInPolicy policy = optIns.getIfAvailable();
        if (policy == null || !policy.covers(p.id(), EnumSet.of(com.aisep.access.api.ContentScope.REQ_DOCS))) {
            return new AiAvailability(false, "Cloud AI opt-in is not approved for this project.");
        }
        return new AiAvailability(true, null);
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }

    private static long version(@Nullable String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new PreconditionRequired();
        }
        Matcher m = IF_MATCH.matcher(ifMatch.trim());
        if (!m.matches()) {
            throw new Errors.BadRequest("IF_MATCH_INVALID", "If-Match must be the ETag you last read.");
        }
        return Long.parseLong(m.group(1));
    }

    static final class PreconditionRequired extends AisepException {
        private static final long serialVersionUID = 1L;

        PreconditionRequired() {
            super("PRECONDITION_REQUIRED", HttpStatus.PRECONDITION_REQUIRED, "Send the If-Match header with the ETag you last read.");
        }
    }
}
