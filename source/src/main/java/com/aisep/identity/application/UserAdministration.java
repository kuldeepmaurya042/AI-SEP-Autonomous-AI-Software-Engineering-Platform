package com.aisep.identity.application;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditQuery;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.api.NewUser;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.SessionRevoker;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.infrastructure.AccountMailer;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.identity.infrastructure.JdbcUserStore.UserRow;
import com.aisep.identity.infrastructure.JdbcUserStore.UserSearch;
import com.aisep.identity.infrastructure.SecurityProperties;
import com.aisep.identity.spi.UserActivitySource;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.shared.PageResult;
import com.aisep.shared.AisepException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * User administration (FR-USR-004..012, FR-AUTH-008, -014, -015). Every change is audited. Changes
 * that could leave no usable administrator are serialized by locking all administrator rows and
 * refused for the last one (FR-USR-011). Users are never deleted (FR-USR-012).
 */
@Service
public class UserAdministration {

    /** How a new user receives the first credential (FR-USR-004). */
    public enum CredentialDelivery {
        TEMPORARY_PASSWORD,
        EMAIL_LINK
    }

    public record AdminUserView(UserSummary user, Set<Capability> capabilities) {}

    public record CreateCommand(
            String username, String email, String displayName, Role role, Set<Capability> capabilities,
            CredentialDelivery delivery, boolean mfaRequired) {}

    /** Partial update; null fields stay unchanged. */
    public record UpdateCommand(
            @Nullable String email, @Nullable String displayName, @Nullable Role role, @Nullable Boolean mfaRequired) {}

    public record Criteria(
            @Nullable String text, @Nullable Role role, @Nullable UserStatus status, @Nullable Capability capability,
            @Nullable Instant lastLoginFrom, @Nullable Instant lastLoginTo, boolean neverLoggedIn,
            String sort, boolean descending) {}

    public record Created(AdminUserView user, @Nullable String temporaryPassword) {}

    public record ActivitySection(String key, String label, List<UserActivitySource.Item> items) {}

    public record Activity(UUID userId, List<ActivitySection> sections) {}

    /** The change would leave no usable administrator. */
    public static final class LastAdmin extends AisepException {
        private static final long serialVersionUID = 1L;

        LastAdmin() {
            super("LAST_ADMIN", HttpStatus.CONFLICT,
                    "This is the last active administrator. Make another user an administrator first.");
        }
    }

    /** The resource changed since the client read it (ERR-04). */
    public static final class StaleVersion extends AisepException {
        private static final long serialVersionUID = 1L;

        StaleVersion() {
            super("STALE_VERSION", HttpStatus.PRECONDITION_FAILED,
                    "Someone else changed this user. Reload and try again.");
        }
    }

    private final JdbcUserStore store;
    private final UserAccountService accounts;
    private final Capabilities capabilities;
    private final SessionRevoker sessions;
    private final JobScheduler jobs;
    private final AuditRecorder audit;
    private final AuditQuery auditQuery;
    private final AccountMailer mailer;
    private final PasswordEncoder encoder;
    private final SecurityProperties properties;
    private final List<UserActivitySource> activitySources;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;

    UserAdministration(JdbcUserStore store, UserAccountService accounts, Capabilities capabilities,
            SessionRevoker sessions, JobScheduler jobs, AuditRecorder audit, AuditQuery auditQuery,
            AccountMailer mailer, PasswordEncoder encoder, SecurityProperties properties,
            List<UserActivitySource> activitySources, TransactionTemplate tx, Clock clock,
            org.springframework.context.ApplicationEventPublisher events) {
        this.store = store;
        this.accounts = accounts;
        this.capabilities = capabilities;
        this.sessions = sessions;
        this.jobs = jobs;
        this.audit = audit;
        this.auditQuery = auditQuery;
        this.mailer = mailer;
        this.encoder = encoder;
        this.properties = properties;
        this.activitySources = List.copyOf(activitySources);
        this.tx = tx;
        this.clock = clock;
        this.events = events;
    }

    // Reading ---------------------------------------------------------------------------------

    public PageResult<AdminUserView> list(Criteria criteria, int page, int size) {
        return tx.execute(status -> {
            Set<UUID> restrict = criteria.capability() == null ? null : capabilities.holders(criteria.capability());
            PageResult<UserRow> rows = store.search(new UserSearch(criteria.text(), criteria.role(), criteria.status(),
                    restrict, criteria.lastLoginFrom(), criteria.lastLoginTo(), criteria.neverLoggedIn(),
                    criteria.sort(), criteria.descending()), page, size);
            Map<UUID, Set<Capability>> caps = capabilities.capabilitiesOf(rows.items().stream().map(UserRow::id).toList());
            List<AdminUserView> items = rows.items().stream()
                    .map(r -> new AdminUserView(r.toSummary(), caps.getOrDefault(r.id(), Set.of())))
                    .toList();
            return new PageResult<>(items, rows.page(), rows.size(), rows.total());
        });
    }

    public AdminUserView get(UUID userId) {
        return tx.execute(status -> view(store.findById(userId).orElseThrow(() -> new Errors.NotFound("The user"))));
    }

    // Creating ---------------------------------------------------------------------------------

    public Created create(UUID actorId, CreateCommand command) {
        if (command.delivery() == CredentialDelivery.EMAIL_LINK && !mailer.available()) {
            throw new Errors.RuleViolation("EMAIL_UNAVAILABLE",
                    "E-mail is not configured, so choose a temporary password instead.");
        }
        String password = Tokens.temporaryPassword();
        String inviteToken = command.delivery() == CredentialDelivery.EMAIL_LINK ? Tokens.newToken() : null;
        Instant inviteExpires = clock.instant().plus(properties.invitationTokenTtl());
        AdminUserView created = tx.execute(status -> {
            UserSummary user = accounts.create(new NewUser(command.username(), command.email(), command.displayName(),
                    command.role(), password, inviteToken == null, command.mfaRequired()));
            for (Capability capability : command.capabilities()) {
                capabilities.grant(actorId, user.id(), capability, "Initial capability at account creation");
            }
            if (inviteToken != null) {
                store.insertResetToken(Ids.newId(), user.id(), Tokens.sha256(inviteToken), inviteExpires);
            }
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("userId", user.id().toString());
            target.put("username", user.username());
            target.put("role", user.role().name());
            target.put("delivery", command.delivery().name());
            target.put("capabilities", command.capabilities().stream().map(Capability::permissionFlag).sorted().toList());
            audit.record(AuditEvent.byUser(actorId, "USER_CREATED", null, target, AuditEvent.Outcome.SUCCESS));
            return view(store.findById(user.id()).orElseThrow());
        });
        if (inviteToken != null) {
            mailer.sendInvitation(created.user().email(), created.user().displayName(), created.user().username(),
                    inviteToken, inviteExpires);
            return new Created(created, null);
        }
        return new Created(created, password);
    }

    // Editing -----------------------------------------------------------------------------------

    public AdminUserView update(UUID actorId, UUID userId, long expectedVersion, UpdateCommand command) {
        return tx.execute(status -> {
            List<UUID> usableAdmins = store.lockUsableAdmins();
            UserRow current = store.lockById(userId).orElseThrow(() -> new Errors.NotFound("The user"));
            if (current.version() != expectedVersion) {
                throw new StaleVersion();
            }
            String email = command.email() == null ? current.email() : command.email().trim();
            String displayName = command.displayName() == null ? current.displayName() : command.displayName().trim();
            Role role = command.role() == null ? current.role() : command.role();
            boolean mfaRequired = command.mfaRequired() == null ? current.mfaRequired() : command.mfaRequired();
            UserAccountService.checkEmail(email);
            UserAccountService.checkDisplayName(displayName);
            if (current.role() == Role.ADMIN && role != Role.ADMIN) {
                requireAnotherUsableAdmin(usableAdmins, current);
            }
            Map<String, Object> changes = new LinkedHashMap<>();
            diff(changes, "email", current.email(), email);
            diff(changes, "displayName", current.displayName(), displayName);
            diff(changes, "role", current.role().name(), role.name());
            diff(changes, "mfaRequired", current.mfaRequired(), mfaRequired);
            if (changes.isEmpty()) {
                return view(current);
            }
            try {
                if (!store.updateDetails(userId, expectedVersion, email, displayName, role, mfaRequired)) {
                    throw new StaleVersion();
                }
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw new Errors.Conflict("EMAIL_TAKEN", "That e-mail address is already in use.");
            }
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("userId", userId.toString());
            target.put("changes", changes);
            audit.record(AuditEvent.byUser(actorId, "USER_UPDATED", null, target, AuditEvent.Outcome.SUCCESS));
            if (role != current.role()) {
                // A privilege change ends the user's sessions so the next sign-in gets a new session (FR-AUTH-003).
                afterCommit(() -> sessions.revokeAll(userId));
            }
            return view(store.findById(userId).orElseThrow());
        });
    }

    public AdminUserView activate(UUID actorId, UUID userId) {
        return changeAccount(actorId, userId, "USER_ACTIVATED", false, user -> {
            if (user.status() != UserStatus.ACTIVE) {
                store.setStatus(user.id(), UserStatus.ACTIVE);
                return true;
            }
            return false;
        });
    }

    /** Deactivates the account; its sessions end at once and its running jobs stop (FR-USR-006, BR-05). */
    public AdminUserView deactivate(UUID actorId, UUID userId) {
        return changeAccount(actorId, userId, "USER_DEACTIVATED", true, user -> {
            if (user.status() != UserStatus.DISABLED) {
                store.setStatus(user.id(), UserStatus.DISABLED);
                return true;
            }
            return false;
        });
    }

    /** Admin lock, independent of failed-login locking (FR-USR-007). */
    public AdminUserView lock(UUID actorId, UUID userId) {
        return changeAccount(actorId, userId, "USER_LOCKED", true, user -> {
            if (!user.adminLocked()) {
                store.setAdminLocked(user.id(), true);
                return true;
            }
            return false;
        });
    }

    /** Clears an admin lock and a failed-login lock (FR-USR-007, FR-AUTH-008). */
    public AdminUserView unlock(UUID actorId, UUID userId) {
        return changeAccount(actorId, userId, "USER_UNLOCKED", false, user -> {
            if (user.adminLocked() || user.lockedUntil() != null || user.failedLoginCount() > 0) {
                store.setAdminLocked(user.id(), false);
                return true;
            }
            return false;
        });
    }

    /** Sets a temporary password the user must change at next sign-in (FR-USR-008). Returns it once. */
    public String resetPassword(UUID actorId, UUID userId) {
        String password = Tokens.temporaryPassword();
        tx.executeWithoutResult(status -> {
            store.lockById(userId).orElseThrow(() -> new Errors.NotFound("The user"));
            store.updatePassword(userId, encoder.encode(password), true);
            store.expireOpenResetTokens(userId);
            audit.record(AuditEvent.byUser(actorId, "USER_PASSWORD_RESET", null,
                    Map.of("userId", userId.toString()), AuditEvent.Outcome.SUCCESS));
            afterCommit(() -> sessions.revokeAll(userId));
        });
        return password;
    }

    /** Removes the user's MFA enrolment; audited, sessions end, and the user is told by e-mail when configured (FR-AUTH-015). */
    public AdminUserView resetMfa(UUID actorId, UUID userId) {
        AdminUserView result = tx.execute(status -> {
            UserRow user = store.lockById(userId).orElseThrow(() -> new Errors.NotFound("The user"));
            store.resetMfa(userId);
            Map<String, Object> target = new HashMap<>();
            target.put("userId", userId.toString());
            target.put("wasEnrolled", user.mfaEnabled());
            target.put("notifiedByEmail", mailer.available());
            audit.record(AuditEvent.byUser(actorId, "USER_MFA_RESET", null, target, AuditEvent.Outcome.SUCCESS));
            afterCommit(() -> sessions.revokeAll(userId));
            return view(store.findById(userId).orElseThrow());
        });
        mailer.sendMfaResetNotice(result.user().email(), result.user().displayName());
        return result;
    }

    // Activity ----------------------------------------------------------------------------------

    /** Recent sign-ins and jobs, plus sections from other modules as they are installed (FR-USR-010). */
    public Activity activity(UUID userId, int limit) {
        int n = Math.max(1, Math.min(limit, 100));
        get(userId);
        List<ActivitySection> sections = new ArrayList<>();
        List<UserActivitySource.Item> logins = Stream.of("LOGIN_SUCCESS", "LOGIN_FAILURE", "LOGOUT")
                .flatMap(type -> auditQuery.search(new AuditQuery.Filter(userId, null, type, null, null), 0, n).items().stream())
                .sorted(Comparator.comparing(AuditQuery.AuditRecord::occurredAt).reversed())
                .limit(n)
                .map(r -> new UserActivitySource.Item(r.occurredAt(), describeLogin(r), null, null))
                .toList();
        sections.add(new ActivitySection("logins", "Sign-ins", logins));
        List<UserActivitySource.Item> jobItems = jobs.recentForUser(userId, n).stream()
                .map(j -> new UserActivitySource.Item(j.createdAt(), j.type() + " — " + j.status(), j.projectId(),
                        j.id().toString()))
                .toList();
        sections.add(new ActivitySection("jobs", "Jobs", jobItems));
        for (UserActivitySource source : activitySources) {
            sections.add(new ActivitySection(source.key(), source.label(), source.recent(userId, n)));
        }
        return new Activity(userId, sections);
    }

    // Helpers -----------------------------------------------------------------------------------

    private interface Change {
        boolean apply(UserRow user);
    }

    private AdminUserView changeAccount(UUID actorId, UUID userId, String event, boolean removesAccess, Change change) {
        return tx.execute(status -> {
            List<UUID> usableAdmins = store.lockUsableAdmins();
            UserRow user = store.lockById(userId).orElseThrow(() -> new Errors.NotFound("The user"));
            if (removesAccess && user.role() == Role.ADMIN) {
                requireAnotherUsableAdmin(usableAdmins, user);
            }
            if (change.apply(user)) {
                audit.record(AuditEvent.byUser(actorId, event, null, Map.of("userId", userId.toString()),
                        AuditEvent.Outcome.SUCCESS));
                if ("USER_DEACTIVATED".equals(event)) {
                    events.publishEvent(new com.aisep.identity.api.UserDeactivated(userId, actorId));
                }
                if (removesAccess) {
                    afterCommit(() -> {
                        sessions.revokeAll(userId);
                        jobs.recheckAuthorization(userId);
                    });
                }
            }
            return view(store.findById(userId).orElseThrow());
        });
    }

    private static void requireAnotherUsableAdmin(List<UUID> usableAdmins, UserRow target) {
        boolean targetUsable = usableAdmins.contains(target.id());
        long others = usableAdmins.stream().filter(id -> !id.equals(target.id())).count();
        if (targetUsable && others == 0) {
            throw new LastAdmin();
        }
    }

    private AdminUserView view(UserRow row) {
        Set<Capability> held = EnumSet.noneOf(Capability.class);
        capabilities.grantsOf(row.id()).forEach(g -> held.add(g.capability()));
        return new AdminUserView(row.toSummary(), held);
    }

    private static void diff(Map<String, Object> changes, String field, Object before, Object after) {
        if (!before.equals(after)) {
            changes.put(field, Map.of("old", before, "new", after));
        }
    }

    private static String describeLogin(AuditQuery.AuditRecord record) {
        return switch (record.eventType()) {
            case "LOGIN_SUCCESS" -> "Signed in";
            case "LOGOUT" -> "Signed out";
            default -> "Failed sign-in" + (record.target().get("reason") instanceof String r ? " (" + r + ")" : "");
        };
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
