package com.aisep.identity.api;

import java.util.Objects;

/** Data for creating an account. The password is checked against the password policy. */
public record NewUser(
        String username,
        String email,
        String displayName,
        Role role,
        String password,
        boolean mustChangePassword,
        boolean mfaRequired) {

    public NewUser {
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(email, "email");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(password, "password");
    }

    @Override
    public String toString() {
        return "NewUser[username=" + username + ", role=" + role + "]";
    }
}
