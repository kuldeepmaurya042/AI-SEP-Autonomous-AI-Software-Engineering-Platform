package com.aisep.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("FR-AUTH-007")
class PasswordPolicyTest {

    private final PasswordPolicy policy = new PasswordPolicy(12, Set.of("password123", "qwertyuiop123"));

    @Test
    void acceptsAStrongPassword() {
        assertThat(policy.violations("Correct-Horse-Battery-9", "alice", "alice@example.com")).isEmpty();
    }

    @Test
    void rejectsShortCommonPersonalAndRepeatedPasswords() {
        assertThat(policy.violations("Short1!", "alice", "a@b.c")).anyMatch(v -> v.contains("at least 12"));
        assertThat(policy.violations("PASSWORD123", "alice", "a@b.c")).anyMatch(v -> v.contains("too common"));
        assertThat(policy.violations("alice.wonderland", "alice.wonderland", "x@y.z")).anyMatch(v -> v.contains("username"));
        assertThat(policy.violations("bob.the.builder", "bob", "bob.the.builder@corp.example")).anyMatch(v -> v.contains("e-mail"));
        assertThat(policy.violations("aaaaaaaaaaaaaaaa", "alice", "a@b.c")).anyMatch(v -> v.contains("single character"));
        assertThat(policy.violations("x".repeat(129) + "Y", "alice", "a@b.c")).anyMatch(v -> v.contains("at most 128"));
    }

    @Test
    void checkThrowsWithAllProblemsInTheMessage() {
        assertThatThrownBy(() -> policy.check("password123", "u", "u@x.y"))
                .isInstanceOf(PasswordPolicy.PasswordRejected.class)
                .hasMessageContaining("at least 12")
                .hasMessageContaining("too common");
    }

    @Test
    void minimumLengthIsBounded() {
        assertThatThrownBy(() -> new PasswordPolicy(6, Set.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
