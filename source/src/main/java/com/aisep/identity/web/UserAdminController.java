package com.aisep.identity.web;

import com.aisep.access.api.Capability;
import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.identity.api.CurrentUser;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.application.UserAdministration.AdminUserView;
import com.aisep.identity.application.UserAdministration.CredentialDelivery;
import com.aisep.identity.application.UserAdministration;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.shared.AisepException;
import com.aisep.shared.Errors;
import com.aisep.shared.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * User administration API (SDD 13.2 "Admin: users"; FR-USR-004..012). Request bodies are separate
 * records that bind only the fields an administrator may set; unknown fields are rejected (SEC-04).
 * Updates use optimistic locking with {@code ETag}/{@code If-Match} (ERR-04).
 */
@RestController
@RequestMapping("/api/v1/admin/users")
class UserAdminController {

    private static final Pattern IF_MATCH = Pattern.compile("^(?:W/)?\"(\\d+)\"$");

    record UserView(UUID id, String username, String email, String displayName, String role, String status,
            boolean mfaEnabled, boolean mfaRequired, boolean mustChangePassword, boolean adminLocked,
            @Nullable Instant lockedUntil, @Nullable Instant lastLoginAt, Instant createdAt, long version,
            List<String> capabilities) {

        static UserView of(AdminUserView view) {
            UserSummary u = view.user();
            return new UserView(u.id(), u.username(), u.email(), u.displayName(), u.role().name(), u.status().name(),
                    u.mfaEnabled(), u.mfaRequired(), u.mustChangePassword(), u.adminLocked(), u.lockedUntil(),
                    u.lastLoginAt(), u.createdAt(), u.version(),
                    view.capabilities().stream().sorted().map(Capability::name).toList());
        }
    }

    record CreateUserRequest(
            @NotBlank @Size(max = 64) String username,
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(max = 120) String displayName,
            @NotNull Role role,
            @Nullable @Size(max = 10) Set<String> capabilities,
            @Nullable CredentialDelivery credentialDelivery,
            @Nullable Boolean mfaRequired) {}

    record CreatedView(UserView user, @Nullable String temporaryPassword) {}

    record UpdateUserRequest(
            @Nullable @Size(max = 254) String email,
            @Nullable @Size(max = 120) String displayName,
            @Nullable Role role,
            @Nullable Boolean mfaRequired) {}

    record TemporaryPassword(String temporaryPassword) {}

    private final UserAdministration admin;

    UserAdminController(UserAdministration admin) {
        this.admin = admin;
    }

    @GetMapping
    @RequiresAccess(Operation.USER_READ)
    PageResult<UserView> list(
            @RequestParam(required = false) @Nullable String q,
            @RequestParam(required = false) @Nullable Role role,
            @RequestParam(required = false) @Nullable UserStatus status,
            @RequestParam(required = false) @Nullable String capability,
            @RequestParam(required = false) @Nullable Instant lastLoginFrom,
            @RequestParam(required = false) @Nullable Instant lastLoginTo,
            @RequestParam(defaultValue = "false") boolean neverLoggedIn,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "username,asc") String sort) {
        String[] parts = sort.split(",", 2);
        if (!JdbcUserStore.sortable(parts[0])) {
            throw new Errors.BadRequest("SORT_INVALID", "Cannot sort by " + parts[0] + ".");
        }
        boolean descending = parts.length > 1 && parts[1].equalsIgnoreCase("desc");
        Capability cap = capability == null || capability.isBlank() ? null : parseCapability(capability);
        PageResult<AdminUserView> result = admin.list(new UserAdministration.Criteria(q, role, status, cap,
                lastLoginFrom, lastLoginTo, neverLoggedIn, parts[0], descending),
                Math.max(0, page), PageResult.clampSize(size));
        return new PageResult<>(result.items().stream().map(UserView::of).toList(), result.page(), result.size(),
                result.total());
    }

    @PostMapping
    @RequiresAccess(Operation.USER_CREATE)
    ResponseEntity<CreatedView> create(@Valid @RequestBody CreateUserRequest body) {
        Set<Capability> caps = EnumSet.noneOf(Capability.class);
        if (body.capabilities() != null) {
            body.capabilities().forEach(c -> caps.add(parseCapability(c)));
        }
        UserAdministration.Created created = admin.create(actor(), new UserAdministration.CreateCommand(
                body.username(), body.email(), body.displayName(), body.role(), caps,
                body.credentialDelivery() == null ? CredentialDelivery.TEMPORARY_PASSWORD : body.credentialDelivery(),
                Boolean.TRUE.equals(body.mfaRequired())));
        UserView view = UserView.of(created.user());
        return ResponseEntity.status(HttpStatus.CREATED)
                .eTag(etag(view.version()))
                .header("Cache-Control", "no-store")
                .body(new CreatedView(view, created.temporaryPassword()));
    }

    @GetMapping("/{id}")
    @RequiresAccess(Operation.USER_READ)
    ResponseEntity<UserView> get(@PathVariable UUID id) {
        UserView view = UserView.of(admin.get(id));
        return ResponseEntity.ok().eTag(etag(view.version())).body(view);
    }

    @PatchMapping("/{id}")
    @RequiresAccess(Operation.USER_UPDATE)
    ResponseEntity<UserView> update(@PathVariable UUID id,
            @RequestHeader(name = "If-Match", required = false) @Nullable String ifMatch,
            @Valid @RequestBody UpdateUserRequest body) {
        long version = parseIfMatch(ifMatch);
        UserView view = UserView.of(admin.update(actor(), id, version,
                new UserAdministration.UpdateCommand(body.email(), body.displayName(), body.role(), body.mfaRequired())));
        return ResponseEntity.ok().eTag(etag(view.version())).body(view);
    }

    @PostMapping("/{id}/activate")
    @RequiresAccess(Operation.USER_ACTIVATE)
    UserView activate(@PathVariable UUID id) {
        return UserView.of(admin.activate(actor(), id));
    }

    @PostMapping("/{id}/deactivate")
    @RequiresAccess(Operation.USER_DEACTIVATE)
    UserView deactivate(@PathVariable UUID id) {
        return UserView.of(admin.deactivate(actor(), id));
    }

    @PostMapping("/{id}/lock")
    @RequiresAccess(Operation.USER_LOCK)
    UserView lock(@PathVariable UUID id) {
        return UserView.of(admin.lock(actor(), id));
    }

    @PostMapping("/{id}/unlock")
    @RequiresAccess(Operation.USER_UNLOCK)
    UserView unlock(@PathVariable UUID id) {
        return UserView.of(admin.unlock(actor(), id));
    }

    @PostMapping("/{id}/reset-password")
    @RequiresAccess(Operation.USER_PASSWORD_RESET)
    ResponseEntity<TemporaryPassword> resetPassword(@PathVariable UUID id) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(new TemporaryPassword(admin.resetPassword(actor(), id)));
    }

    @PostMapping("/{id}/reset-mfa")
    @RequiresAccess(Operation.USER_MFA_RESET)
    UserView resetMfa(@PathVariable UUID id) {
        return UserView.of(admin.resetMfa(actor(), id));
    }

    @GetMapping("/{id}/activity")
    @RequiresAccess(Operation.USER_ACTIVITY_READ)
    UserAdministration.Activity activity(@PathVariable UUID id, @RequestParam(defaultValue = "20") int limit) {
        return admin.activity(id, limit);
    }

    private static UUID actor() {
        return CurrentUser.require().userId();
    }

    private static Capability parseCapability(String value) {
        return Capability.parse(value)
                .orElseThrow(() -> new Errors.BadRequest("CAPABILITY_UNKNOWN", "Unknown capability " + value + "."));
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }

    private static long parseIfMatch(@Nullable String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new PreconditionRequired();
        }
        Matcher m = IF_MATCH.matcher(ifMatch.trim());
        if (!m.matches()) {
            throw new Errors.BadRequest("IF_MATCH_INVALID", "If-Match must be the ETag of the user.");
        }
        return Long.parseLong(m.group(1));
    }

    /** Updates must say which version they change (ERR-04). */
    static final class PreconditionRequired extends AisepException {
        private static final long serialVersionUID = 1L;

        PreconditionRequired() {
            super("PRECONDITION_REQUIRED", HttpStatus.PRECONDITION_REQUIRED,
                    "Send the If-Match header with the ETag you last read.");
        }
    }
}
