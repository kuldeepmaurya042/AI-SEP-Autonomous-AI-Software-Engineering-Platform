package com.aisep.identity.application;

import com.aisep.identity.api.NewUser;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.identity.infrastructure.PasswordPolicySettings;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates and reads accounts; the password is checked and hashed here. */
@Service
class UserAccountService implements UserAccounts {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,64}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,64}@[^@\\s]{1,189}");

    private final JdbcUserStore store;
    private final PasswordPolicySettings policy;
    private final PasswordEncoder encoder;

    UserAccountService(JdbcUserStore store, PasswordPolicySettings policy, PasswordEncoder encoder) {
        this.store = store;
        this.policy = policy;
        this.encoder = encoder;
    }

    @Override
    @Transactional
    public UserSummary create(NewUser user) {
        String username = user.username().trim();
        String email = user.email().trim();
        String displayName = user.displayName().trim();
        if (!USERNAME.matcher(username).matches()) {
            throw new Errors.BadRequest(
                    "USERNAME_INVALID", "Usernames use 3–64 letters, digits, dots, dashes or underscores.");
        }
        checkEmail(email);
        checkDisplayName(displayName);
        policy.policy().check(user.password(), username, email);
        UUID id = Ids.newId();
        try {
            store.insert(
                    new JdbcUserStore.UserRow(
                            id, username, email, displayName, user.role(), UserStatus.ACTIVE,
                            encoder.encode(user.password()), user.mustChangePassword(), 0, null, false,
                            false, user.mfaRequired(), null, Instant.now(), 0));
        } catch (DuplicateKeyException e) {
            String message = String.valueOf(e.getMessage());
            if (message.contains("ux_users_email")) {
                throw new Errors.Conflict("EMAIL_TAKEN", "That e-mail address is already in use.");
            }
            throw new Errors.Conflict("USERNAME_TAKEN", "That username is already in use.");
        }
        return store.findById(id).orElseThrow().toSummary();
    }

    static void checkEmail(String email) {
        if (!EMAIL.matcher(email).matches()) {
            throw new Errors.BadRequest("EMAIL_INVALID", "Enter a valid e-mail address.");
        }
    }

    static void checkDisplayName(String displayName) {
        if (displayName.isEmpty() || displayName.length() > 120) {
            throw new Errors.BadRequest("DISPLAY_NAME_INVALID", "Display names use 1–120 characters.");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserSummary> find(UUID userId) {
        return store.findById(userId).map(JdbcUserStore.UserRow::toSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<UUID, UserSummary> findAll(java.util.Collection<UUID> userIds) {
        java.util.Map<UUID, UserSummary> result = new java.util.HashMap<>();
        store.findAll(userIds).forEach(r -> result.put(r.id(), r.toSummary()));
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<UserSummary> searchActive(String text, int limit) {
        return store.search(new JdbcUserStore.UserSearch(text, null, UserStatus.ACTIVE, null, null, null, false,
                "username", false), 0, Math.max(1, Math.min(limit, 50))).items().stream()
                .map(JdbcUserStore.UserRow::toSummary).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long countActiveAdmins() {
        return store.countActiveAdmins();
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<UserSummary> activeAdmins() {
        return store.search(new JdbcUserStore.UserSearch(null, com.aisep.identity.api.Role.ADMIN, UserStatus.ACTIVE, null, null,
                null, false, "username", false), 0, 500).items().stream().map(JdbcUserStore.UserRow::toSummary).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Statistics statistics() {
        return store.statistics();
    }
}
