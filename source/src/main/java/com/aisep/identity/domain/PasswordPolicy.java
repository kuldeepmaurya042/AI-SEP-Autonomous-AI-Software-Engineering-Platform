package com.aisep.identity.domain;

import com.aisep.shared.AisepException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Password rules (FR-AUTH-007): minimum length, maximum 128 characters, not a commonly used or
 * breached password from the bundled list, not the username or e-mail, not one repeated character.
 */
public final class PasswordPolicy {

    public static final int MAX_LENGTH = 128;

    private final int minLength;
    private final Set<String> commonPasswords;

    public PasswordPolicy(int minLength, Set<String> commonPasswords) {
        if (minLength < 8 || minLength > MAX_LENGTH) {
            throw new IllegalArgumentException("Minimum password length must be 8..128");
        }
        this.minLength = minLength;
        this.commonPasswords = Set.copyOf(commonPasswords);
    }

    public int minLength() {
        return minLength;
    }

    /** Returns the rules the password breaks; empty when it is acceptable. */
    public List<String> violations(String password, String username, String email) {
        List<String> problems = new ArrayList<>();
        if (password.length() < minLength) {
            problems.add("Use at least " + minLength + " characters.");
        }
        if (password.length() > MAX_LENGTH) {
            problems.add("Use at most " + MAX_LENGTH + " characters.");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (commonPasswords.contains(lower)) {
            problems.add("This password is too common.");
        }
        String emailLower = email.toLowerCase(Locale.ROOT);
        String localPart = emailLower.contains("@") ? emailLower.substring(0, emailLower.indexOf('@')) : emailLower;
        if (!username.isEmpty() && lower.equals(username.toLowerCase(Locale.ROOT))
                || lower.equals(emailLower)
                || (!localPart.isEmpty() && lower.equals(localPart))) {
            problems.add("The password must not be your username or e-mail address.");
        }
        if (!password.isEmpty() && password.chars().distinct().count() == 1) {
            problems.add("The password must not repeat a single character.");
        }
        return problems;
    }

    /** Throws {@link PasswordRejected} if the password breaks a rule. */
    public void check(String password, String username, String email) {
        List<String> problems = violations(password, username, email);
        if (!problems.isEmpty()) {
            throw new PasswordRejected(problems);
        }
    }

    /** The password does not meet the policy. */
    public static final class PasswordRejected extends AisepException {
        private static final long serialVersionUID = 1L;

        public PasswordRejected(List<String> problems) {
            super("PASSWORD_POLICY", HttpStatus.UNPROCESSABLE_CONTENT, String.join(" ", problems));
        }
    }
}
