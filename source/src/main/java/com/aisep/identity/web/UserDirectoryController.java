package com.aisep.identity.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.identity.api.UserAccounts;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Minimal directory of active users for choosing project members: name and username only, at
 * least two characters of search text, at most 20 results.
 */
@RestController
class UserDirectoryController {

    record Entry(UUID id, String username, String displayName) {}

    private final UserAccounts accounts;

    UserDirectoryController(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/api/v1/users/directory")
    @RequiresAccess(Operation.USER_DIRECTORY_READ)
    List<Entry> search(@RequestParam String q) {
        if (q.trim().length() < 2) {
            return List.of();
        }
        String needle = q.trim().toLowerCase(java.util.Locale.ROOT);
        // Match on username and display name only, so the directory cannot be used to probe e-mail addresses.
        return accounts.searchActive(q, 50).stream()
                .filter(u -> u.username().toLowerCase(java.util.Locale.ROOT).contains(needle)
                        || u.displayName().toLowerCase(java.util.Locale.ROOT).contains(needle))
                .limit(20)
                .map(u -> new Entry(u.id(), u.username(), u.displayName())).toList();
    }
}
