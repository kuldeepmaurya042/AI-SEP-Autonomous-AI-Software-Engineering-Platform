package com.aisep.project.application;

import com.aisep.access.api.ProjectRole;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.AutonomyMode;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.project.api.ProjectSummary;
import com.aisep.project.api.RepositoryMode;
import com.aisep.project.api.Stage;
import com.aisep.project.domain.ProjectStateMachine;
import com.aisep.project.infrastructure.JdbcProjectStore;
import com.aisep.project.infrastructure.JdbcProjectStore.MemberRow;
import com.aisep.project.infrastructure.JdbcProjectStore.ProjectRow;
import com.aisep.project.infrastructure.JdbcProjectStore.SettingsRow;
import com.aisep.project.infrastructure.JdbcProjectStore.TransferRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.shared.PageResult;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Projects, membership, settings, ownership and lifecycle (FR-PRJ-001..011, BR-10..14). Callers
 * have already passed the access decision for the operation; this service enforces the business
 * rules (one Owner, member constraints, mode locks, state machine). Every change is audited.
 */
@Service
public class ProjectService implements ProjectDirectory, ProjectLifecycle {

    public record CreateCommand(String name, @Nullable String description, @Nullable String key, AutonomyMode autonomyMode,
            @Nullable Set<Stage> targetScope, RepositoryMode repositoryMode) {}

    public record UpdateCommand(@Nullable String name, @Nullable String description, @Nullable AutonomyMode autonomyMode,
            @Nullable RepositoryMode repositoryMode) {}

    public record SettingsCommand(Set<Stage> targetScope, List<String> buildCommands, List<String> testCommands,
            int cycleLimit) {}

    public record Settings(Set<Stage> targetScope, List<String> buildCommands, List<String> testCommands, int cycleLimit,
            long version) {}

    public record Member(UUID userId, String username, String displayName, boolean active, ProjectRole role,
            Instant addedAt) {}

    public record Project(ProjectRow row, Settings settings) {}

    public record Transfer(UUID id, UUID projectId, String projectKey, String projectName, UUID fromUser,
            String fromName, UUID toUser, String status, Instant createdAt) {}

    static final int MAX_COMMANDS = 20;
    static final int MAX_COMMAND_LENGTH = 500;

    private final JdbcProjectStore store;
    private final UserAccounts users;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;
    private final com.aisep.access.api.AccessDecisions decisions;

    private final org.springframework.context.ApplicationEventPublisher events;

    ProjectService(JdbcProjectStore store, UserAccounts users, AuditRecorder audit, JsonMapper json, Clock clock,
            com.aisep.access.api.AccessDecisions decisions, org.springframework.context.ApplicationEventPublisher events) {
        this.decisions = decisions;
        this.events = events;
        this.store = store;
        this.users = users;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    // Directory and lifecycle API ------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<UUID, ProjectRole> memberRoles(UUID projectId) {
        java.util.Map<UUID, ProjectRole> m = new java.util.LinkedHashMap<>();
        store.members(projectId).forEach(r -> m.put(r.userId(), r.role()));
        return m;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<UUID, ProjectRole> membershipsOf(UUID userId) {
        return store.membershipsOf(userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> inStates(java.util.Set<ProjectState> states) {
        return store.inStates(states.stream().map(Enum::name).toList());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ProjectSummary> find(UUID projectId) {
        return store.find(projectId).map(p -> new ProjectSummary(p.id(), p.key(), p.name(), p.ownerId(), p.state(),
                p.autonomyMode(), p.repositoryMode(), store.settings(p.id()).map(SettingsRow::targetScope).orElse(Set.of())));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ProjectDirectory.Commands> commands(UUID projectId) {
        return store.find(projectId).map(p -> {
            Settings s = settingsOf(projectId);
            return new ProjectDirectory.Commands(s.buildCommands(), s.testCommands());
        });
    }

    @Override
    @Transactional(readOnly = true)
    public int cycleLimit(UUID projectId) {
        return store.settings(projectId).map(JdbcProjectStore.SettingsRow::cycleLimit).orElse(5);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ProjectRole> roleOf(UUID projectId, UUID userId) {
        return store.roleOf(projectId, userId);
    }

    @Override
    @Transactional
    public void transition(UUID projectId, ProjectState expected, ProjectState target, @Nullable UUID actorId, String reason) {
        ProjectRow p = store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (p.state() != expected || !ProjectStateMachine.canMove(expected, target)) {
            throw ProjectErrors.conflict("STATE_TRANSITION_INVALID",
                    "The project cannot move from " + p.state() + " to " + target + ".");
        }
        store.setState(projectId, target, null);
        audit.record(new AuditEvent(actorId, actorId == null ? AuditEvent.ActorType.SYSTEM : AuditEvent.ActorType.USER,
                "PROJECT_STATE_CHANGED", projectId, Map.of("from", expected.name(), "to", target.name(), "reason", reason),
                AuditEvent.Outcome.SUCCESS));
    }

    // Projects ------------------------------------------------------------------------------

    @Transactional
    public Project create(UUID actorId, CreateCommand command) {
        String name = cleanName(command.name());
        String description = cleanDescription(command.description());
        String key = command.key() == null || command.key().isBlank() ? generateKey(name) : command.key().trim().toUpperCase(Locale.ROOT);
        if (!key.matches("[A-Z][A-Z0-9]{1,9}")) {
            throw new Errors.BadRequest("PROJECT_KEY_INVALID", "Project keys are 2–10 capital letters or digits, starting with a letter.");
        }
        Set<Stage> scope = command.targetScope() == null ? EnumSet.allOf(Stage.class) : command.targetScope();
        UUID id = Ids.newId();
        Instant now = clock.instant();
        try {
            store.insert(new ProjectRow(id, key, name, description, actorId, ProjectState.DRAFT, null,
                    command.autonomyMode(), command.repositoryMode(), actorId, null, now, now, 0));
        } catch (DuplicateKeyException e) {
            throw ProjectErrors.conflict("PROJECT_KEY_TAKEN", "That project key is already in use.");
        }
        store.insertSettings(id, scope);
        store.insertMember(id, actorId, ProjectRole.OWNER, actorId);
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("key", key);
        target.put("name", name);
        target.put("autonomyMode", command.autonomyMode().name());
        target.put("repositoryMode", command.repositoryMode().name());
        target.put("targetScope", scope.stream().map(Stage::name).sorted().toList());
        audit.record(AuditEvent.byUser(actorId, "PROJECT_CREATED", id, target, AuditEvent.Outcome.SUCCESS));
        return get(id);
    }

    @Transactional(readOnly = true)
    public PageResult<ProjectRow> list(UUID userId, boolean admin, @Nullable String text, boolean includeArchived,
            int page, int size) {
        return store.list(userId, admin, text, includeArchived, page, size);
    }

    @Transactional(readOnly = true)
    public Map<UUID, ProjectRole> rolesOf(UUID userId) {
        return store.rolesOf(userId);
    }

    @Transactional(readOnly = true)
    public Project get(UUID projectId) {
        ProjectRow row = store.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        return new Project(row, settingsOf(projectId));
    }

    @Transactional
    public Project update(UUID actorId, UUID projectId, long expectedVersion, UpdateCommand command) {
        ProjectRow p = store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (p.version() != expectedVersion) {
            throw ProjectErrors.stale();
        }
        String name = command.name() == null ? p.name() : cleanName(command.name());
        String description = command.description() == null ? p.description() : cleanDescription(command.description());
        AutonomyMode mode = command.autonomyMode() == null ? p.autonomyMode() : command.autonomyMode();
        RepositoryMode repo = command.repositoryMode() == null ? p.repositoryMode() : command.repositoryMode();
        boolean preBaseline = ProjectState.PRE_BASELINE.contains(p.state());
        if (mode != p.autonomyMode() && !preBaseline) {
            // FR-PRJ-008: after the baseline a mode change needs a new approval (approval module, M4).
            throw ProjectErrors.rule("AUTONOMY_CHANGE_NEEDS_APPROVAL",
                    "After the baseline is approved, changing the autonomy mode needs a new approval.");
        }
        if (repo != p.repositoryMode() && !preBaseline) {
            throw ProjectErrors.rule("REPOSITORY_MODE_LOCKED", "The repository mode can only change before the baseline.");
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        diff(changes, "name", p.name(), name);
        diff(changes, "description", p.description(), description);
        diff(changes, "autonomyMode", p.autonomyMode().name(), mode.name());
        diff(changes, "repositoryMode", p.repositoryMode().name(), repo.name());
        if (!changes.isEmpty()) {
            if (!store.updateDetails(projectId, expectedVersion, name, description, mode, repo)) {
                throw ProjectErrors.stale();
            }
            audit.record(AuditEvent.byUser(actorId, "PROJECT_UPDATED", projectId, Map.of("changes", changes),
                    AuditEvent.Outcome.SUCCESS));
        }
        return get(projectId);
    }

    @Transactional
    public Settings updateSettings(UUID actorId, UUID projectId, long expectedVersion, SettingsCommand command) {
        store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        Settings current = settingsOf(projectId);
        if (current.version() != expectedVersion) {
            throw ProjectErrors.stale();
        }
        if (command.cycleLimit() < 1 || command.cycleLimit() > 20) {
            throw new Errors.BadRequest("CYCLE_LIMIT_INVALID", "The fix-loop cycle limit is between 1 and 20.");
        }
        List<String> build = cleanCommands(command.buildCommands());
        List<String> test = cleanCommands(command.testCommands());
        if (!store.updateSettings(projectId, expectedVersion, command.targetScope(), json.writeValueAsString(build),
                json.writeValueAsString(test), command.cycleLimit())) {
            throw ProjectErrors.stale();
        }
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("targetScope", command.targetScope().stream().map(Stage::name).sorted().toList());
        target.put("cycleLimit", command.cycleLimit());
        target.put("buildCommands", build.size());
        target.put("testCommands", test.size());
        audit.record(AuditEvent.byUser(actorId, "PROJECT_SETTINGS_UPDATED", projectId, target, AuditEvent.Outcome.SUCCESS));
        return settingsOf(projectId);
    }

    /** Archives the project (read-only); pending ownership transfers are cancelled (FR-PRJ-011). */
    @Transactional
    public Project archive(UUID actorId, UUID projectId) {
        ProjectRow p = store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (!ProjectStateMachine.canSuspend(p.state(), ProjectState.ARCHIVED)) {
            throw ProjectErrors.conflict("ALREADY_ARCHIVED", "The project is already archived.");
        }
        ProjectState remember = p.state() == ProjectState.FROZEN ? p.previousState() : p.state();
        store.setState(projectId, ProjectState.ARCHIVED, remember);
        store.cancelPendingTransfers(projectId);
        audit.record(AuditEvent.byUser(actorId, "PROJECT_ARCHIVED", projectId, Map.of("from", p.state().name()),
                AuditEvent.Outcome.SUCCESS));
        return get(projectId);
    }

    /** Restores an archived project; it returns frozen if its Owner is still deactivated (BR-14). */
    @Transactional
    public Project restore(UUID actorId, UUID projectId) {
        ProjectRow p = store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (p.state() != ProjectState.ARCHIVED || p.previousState() == null) {
            throw ProjectErrors.conflict("NOT_ARCHIVED", "Only an archived project can be restored.");
        }
        boolean ownerActive = users.find(p.ownerId()).map(u -> u.status() == UserStatus.ACTIVE).orElse(false);
        ProjectState target = ownerActive ? p.previousState() : ProjectState.FROZEN;
        store.setState(projectId, target, ownerActive ? null : p.previousState());
        audit.record(AuditEvent.byUser(actorId, "PROJECT_RESTORED", projectId, Map.of("to", target.name()),
                AuditEvent.Outcome.SUCCESS));
        return get(projectId);
    }

    /** Hard delete by an administrator, archived projects only (FR-PRJ-011, ISS-15); audit records stay. */
    @Transactional
    public void hardDelete(UUID actorId, UUID projectId) {
        ProjectRow p = store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (p.state() != ProjectState.ARCHIVED) {
            throw ProjectErrors.conflict("NOT_ARCHIVED", "Archive the project before deleting it.");
        }
        // BR-20: a hard delete uses up its destructive-operation authorization (single use).
        if (!decisions.consumeDestructiveAuthorization(com.aisep.access.api.AccessRequest
                .of(actorId, com.aisep.access.api.Operation.PROJECT_HARD_DELETE, projectId).withTarget(projectId.toString()))) {
            throw new com.aisep.access.api.AccessDenied(com.aisep.access.api.AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);
        }
        store.delete(projectId);
        audit.record(AuditEvent.byUser(actorId, "PROJECT_DELETED", projectId, Map.of("key", p.key(), "name", p.name()),
                AuditEvent.Outcome.SUCCESS));
        events.publishEvent(new com.aisep.project.api.ProjectDeleted(projectId, p.key()));
    }

    // Members -------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<Member> members(UUID projectId) {
        List<MemberRow> rows = store.members(projectId);
        Map<UUID, UserSummary> people = users.findAll(rows.stream().map(MemberRow::userId).toList());
        List<Member> result = new ArrayList<>();
        for (MemberRow r : rows) {
            UserSummary u = people.get(r.userId());
            result.add(new Member(r.userId(), u == null ? "?" : u.username(), u == null ? "?" : u.displayName(),
                    u != null && u.status() == UserStatus.ACTIVE, r.role(), r.addedAt()));
        }
        return result;
    }

    /** Adds a Contributor or Viewer; membership never grants capabilities (FR-PRJ-002, BR-13). */
    @Transactional
    public Member addMember(UUID actorId, UUID projectId, UUID userId, ProjectRole role) {
        store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        requireMemberRole(role);
        UserSummary user = users.find(userId).filter(u -> u.status() == UserStatus.ACTIVE)
                .orElseThrow(() -> ProjectErrors.rule("USER_NOT_ACTIVE", "Only active users can be added."));
        if (store.roleOf(projectId, userId).isPresent()) {
            throw ProjectErrors.conflict("ALREADY_MEMBER", "The user is already a member.");
        }
        store.insertMember(projectId, userId, role, actorId);
        audit.record(AuditEvent.byUser(actorId, "MEMBER_ADDED", projectId,
                Map.of("userId", userId.toString(), "role", role.name()), AuditEvent.Outcome.SUCCESS));
        return members(projectId).stream().filter(m -> m.userId().equals(user.id())).findFirst().orElseThrow();
    }

    @Transactional
    public Member changeMemberRole(UUID actorId, UUID projectId, UUID userId, ProjectRole role) {
        store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        requireMemberRole(role);
        ProjectRole current = store.roleOf(projectId, userId).orElseThrow(() -> new Errors.NotFound("The member"));
        if (current == ProjectRole.OWNER) {
            throw ProjectErrors.rule("OWNER_ROLE_FIXED", "Transfer ownership to change the Owner's role.");
        }
        if (current != role) {
            store.setMemberRole(projectId, userId, role);
            audit.record(AuditEvent.byUser(actorId, "MEMBER_ROLE_CHANGED", projectId,
                    Map.of("userId", userId.toString(), "old", current.name(), "new", role.name()), AuditEvent.Outcome.SUCCESS));
        }
        return members(projectId).stream().filter(m -> m.userId().equals(userId)).findFirst().orElseThrow();
    }

    @Transactional
    public void removeMember(UUID actorId, UUID projectId, UUID userId) {
        store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        ProjectRole current = store.roleOf(projectId, userId).orElseThrow(() -> new Errors.NotFound("The member"));
        if (current == ProjectRole.OWNER) {
            throw ProjectErrors.rule("OWNER_CANNOT_BE_REMOVED", "The Owner cannot be removed; transfer ownership first.");
        }
        store.deleteMember(projectId, userId);
        store.pendingTransfer(projectId).filter(t -> t.toUser().equals(userId))
                .ifPresent(t -> store.decideTransfer(t.id(), "CANCELLED"));
        audit.record(AuditEvent.byUser(actorId, "MEMBER_REMOVED", projectId,
                Map.of("userId", userId.toString(), "role", current.name()), AuditEvent.Outcome.SUCCESS));
    }

    // Ownership -----------------------------------------------------------------------------

    /** The Owner proposes a transfer to an active member; it completes when they accept (FR-PRJ-005). */
    @Transactional
    public Transfer proposeTransfer(UUID actorId, UUID projectId, UUID toUser) {
        ProjectRow p = store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (!p.ownerId().equals(actorId)) {
            throw ProjectErrors.rule("NOT_OWNER", "Only the Owner can transfer ownership.");
        }
        ProjectRole role = store.roleOf(projectId, toUser)
                .orElseThrow(() -> ProjectErrors.rule("NOT_A_MEMBER", "Ownership can only go to a member of the project."));
        if (role == ProjectRole.OWNER) {
            throw ProjectErrors.rule("ALREADY_OWNER", "That user is already the Owner.");
        }
        users.find(toUser).filter(u -> u.status() == UserStatus.ACTIVE)
                .orElseThrow(() -> ProjectErrors.rule("USER_NOT_ACTIVE", "Ownership can only go to an active user."));
        store.cancelPendingTransfers(projectId);
        UUID id = Ids.newId();
        store.insertTransfer(id, projectId, actorId, toUser, "PENDING", null, false);
        audit.record(AuditEvent.byUser(actorId, "OWNERSHIP_TRANSFER_PROPOSED", projectId,
                Map.of("transferId", id.toString(), "toUser", toUser.toString()), AuditEvent.Outcome.SUCCESS));
        return transferView(store.lockTransfer(id).orElseThrow(), p);
    }

    @Transactional(readOnly = true)
    public List<Transfer> incomingTransfers(UUID userId) {
        return store.pendingFor(userId).stream()
                .map(t -> transferView(t, store.find(t.projectId()).orElseThrow()))
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<Transfer> pendingTransfer(UUID projectId) {
        return store.pendingTransfer(projectId).map(t -> transferView(t, store.find(projectId).orElseThrow()));
    }

    /** The recipient accepts or declines. Accepting swaps Owner and recipient atomically (BR-10). */
    @Transactional
    public Transfer decideTransfer(UUID actorId, UUID transferId, boolean accept) {
        TransferRow t = store.lockTransfer(transferId).filter(x -> x.toUser().equals(actorId))
                .orElseThrow(() -> new Errors.NotFound("The ownership transfer"));
        ProjectRow p = store.lock(t.projectId()).orElseThrow(() -> new Errors.NotFound("The project"));
        if (!"PENDING".equals(t.status())) {
            throw ProjectErrors.conflict("TRANSFER_DECIDED", "This transfer was already decided.");
        }
        if (!accept) {
            store.decideTransfer(transferId, "DECLINED");
            audit.record(AuditEvent.byUser(actorId, "OWNERSHIP_TRANSFER_DECLINED", p.id(),
                    Map.of("transferId", transferId.toString()), AuditEvent.Outcome.SUCCESS));
            return transferView(store.lockTransfer(transferId).orElseThrow(), p);
        }
        if (p.state().suspended() || !p.ownerId().equals(t.fromUser()) || store.roleOf(p.id(), actorId).isEmpty()) {
            store.decideTransfer(transferId, "CANCELLED");
            throw ProjectErrors.conflict("TRANSFER_NO_LONGER_VALID", "This transfer is no longer valid.");
        }
        swapOwner(p, actorId);
        store.decideTransfer(transferId, "ACCEPTED");
        audit.record(AuditEvent.byUser(actorId, "OWNERSHIP_TRANSFERRED", p.id(),
                Map.of("transferId", transferId.toString(), "fromUser", p.ownerId().toString(), "toUser", actorId.toString()),
                AuditEvent.Outcome.SUCCESS));
        return transferView(store.lockTransfer(transferId).orElseThrow(), p);
    }

    /** Admin reassigns ownership with a mandatory justification; unfreezes a frozen project (FR-PRJ-006, -007). */
    @Transactional
    public Project reassignOwner(UUID actorId, UUID projectId, UUID newOwner, String justification) {
        String reason = justification == null ? "" : justification.trim();
        if (reason.length() < 10 || reason.length() > 1000) {
            throw new Errors.BadRequest("JUSTIFICATION_REQUIRED", "Give a justification of 10 to 1000 characters.");
        }
        ProjectRow p = store.lock(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (p.state() == ProjectState.ARCHIVED) {
            throw ProjectErrors.conflict("PROJECT_ARCHIVED", "Restore the project first.");
        }
        users.find(newOwner).filter(u -> u.status() == UserStatus.ACTIVE)
                .orElseThrow(() -> ProjectErrors.rule("USER_NOT_ACTIVE", "Ownership can only go to an active user."));
        store.cancelPendingTransfers(projectId);
        if (!p.ownerId().equals(newOwner)) {
            if (store.roleOf(projectId, newOwner).isEmpty()) {
                store.insertMember(projectId, newOwner, ProjectRole.VIEWER, actorId);
            }
            swapOwner(p, newOwner);
        }
        store.insertTransfer(Ids.newId(), projectId, p.ownerId(), newOwner, "REASSIGNED", reason, true);
        if (p.state() == ProjectState.FROZEN) {
            store.setState(projectId, p.previousState(), null);
        }
        Map<String, Object> target = new HashMap<>();
        target.put("fromUser", p.ownerId().toString());
        target.put("toUser", newOwner.toString());
        target.put("justification", reason);
        target.put("unfrozen", p.state() == ProjectState.FROZEN);
        audit.record(AuditEvent.byUser(actorId, "OWNERSHIP_REASSIGNED", projectId, target, AuditEvent.Outcome.SUCCESS));
        return get(projectId);
    }

    /** Freezes every active project the user owns (FR-PRJ-007, BR-14). */
    @Transactional
    public int freezeProjectsOf(UUID ownerId) {
        int frozen = 0;
        for (UUID id : store.ownedActive(ownerId)) {
            ProjectRow p = store.lock(id).orElseThrow();
            if (!p.ownerId().equals(ownerId) || !ProjectStateMachine.canSuspend(p.state(), ProjectState.FROZEN)) {
                continue;
            }
            store.setState(id, ProjectState.FROZEN, p.state());
            store.cancelPendingTransfers(id);
            audit.record(AuditEvent.bySystem("PROJECT_FROZEN", id,
                    Map.of("ownerId", ownerId.toString(), "from", p.state().name()), AuditEvent.Outcome.SUCCESS));
            frozen++;
        }
        return frozen;
    }

    // Helpers -------------------------------------------------------------------------------

    private void swapOwner(ProjectRow p, UUID newOwner) {
        // Demote first so the one-owner index is never violated, then promote, inside one transaction.
        if (store.roleOf(p.id(), p.ownerId()).isPresent()) {
            store.setMemberRole(p.id(), p.ownerId(), ProjectRole.CONTRIBUTOR);
        }
        store.setMemberRole(p.id(), newOwner, ProjectRole.OWNER);
        store.setOwner(p.id(), newOwner);
    }

    private Settings settingsOf(UUID projectId) {
        SettingsRow s = store.settings(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        return new Settings(s.targetScope(), commands(s.buildCommandsJson()), commands(s.testCommandsJson()),
                s.cycleLimit(), s.version());
    }

    private List<String> commands(String value) {
        String[] parsed = json.readValue(value, String[].class);
        return List.of(parsed);
    }

    private Transfer transferView(TransferRow t, ProjectRow p) {
        String fromName = users.find(t.fromUser()).map(UserSummary::displayName).orElse("?");
        return new Transfer(t.id(), p.id(), p.key(), p.name(), t.fromUser(), fromName, t.toUser(), t.status(), t.createdAt());
    }

    private static void requireMemberRole(ProjectRole role) {
        if (role == ProjectRole.OWNER) {
            throw ProjectErrors.rule("OWNER_BY_TRANSFER_ONLY", "A project gets a new Owner only through ownership transfer.");
        }
    }

    private static String cleanName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 120) {
            throw new Errors.BadRequest("PROJECT_NAME_INVALID", "Project names use 1–120 characters.");
        }
        return trimmed;
    }

    private static String cleanDescription(@Nullable String description) {
        String trimmed = description == null ? "" : description.trim();
        if (trimmed.length() > 4000) {
            throw new Errors.BadRequest("PROJECT_DESCRIPTION_TOO_LONG", "Keep the description under 4000 characters.");
        }
        return trimmed;
    }

    private static List<String> cleanCommands(List<String> commands) {
        if (commands.size() > MAX_COMMANDS) {
            throw new Errors.BadRequest("TOO_MANY_COMMANDS", "At most " + MAX_COMMANDS + " commands.");
        }
        List<String> result = new ArrayList<>();
        for (String c : commands) {
            String trimmed = c == null ? "" : c.trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_COMMAND_LENGTH || trimmed.contains("\n")) {
                throw new Errors.BadRequest("COMMAND_INVALID", "Each command is one line of 1–" + MAX_COMMAND_LENGTH + " characters.");
            }
            result.add(trimmed);
        }
        return result;
    }

    private String generateKey(String name) {
        String letters = name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (letters.isEmpty() || !Character.isLetter(letters.charAt(0))) {
            letters = "P" + letters;
        }
        String base = letters.length() >= 2 ? letters.substring(0, Math.min(6, letters.length())) : letters + "X";
        if (!store.keyExists(base)) {
            return base;
        }
        for (int i = 2; i < 10_000; i++) {
            String candidate = base.substring(0, Math.min(base.length(), 10 - String.valueOf(i).length())) + i;
            if (!store.keyExists(candidate)) {
                return candidate;
            }
        }
        throw ProjectErrors.conflict("PROJECT_KEY_TAKEN", "Choose a project key.");
    }

    private static void diff(Map<String, Object> changes, String field, Object before, Object after) {
        if (!before.equals(after)) {
            changes.put(field, Map.of("old", before, "new", after));
        }
    }
}
