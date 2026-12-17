package com.aisep.identity;

import com.aisep.identity.api.NewUser;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test endpoints and helpers shared by identity integration tests. */
public final class IdentityTestSupport {

    public static final String PASSWORD = "Correct-Horse-Battery-9";

    private IdentityTestSupport() {}

    /** Endpoints that need a full session or an administrator, to observe authorization. */
    @TestConfiguration
    public static class ProbeEndpoints {
        @RestController
        static class Probe {
            @GetMapping("/api/v1/test/full")
            @com.aisep.access.api.RequiresAccess(com.aisep.access.api.Operation.DASHBOARD_READ)
            String full() {
                return "ok";
            }

            @GetMapping("/api/v1/admin/test/ping")
            @com.aisep.access.api.RequiresAccess(com.aisep.access.api.Operation.USER_READ)
            String adminPing() {
                return "pong";
            }
        }
    }

    public static UserSummary newUser(UserAccounts accounts, Role role, boolean mustChange, boolean mfaRequired) {
        String name = "u" + UUID.randomUUID().toString().substring(0, 12);
        return accounts.create(new NewUser(name, name + "@example.test", "Test " + name, role, PASSWORD,
                mustChange, mfaRequired));
    }

    /** Decodes RFC 4648 base32 (no padding), for computing TOTP codes in tests. */
    public static byte[] base32(String value) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (char c : value.toCharArray()) {
            buffer = (buffer << 5) | alphabet.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }
}
