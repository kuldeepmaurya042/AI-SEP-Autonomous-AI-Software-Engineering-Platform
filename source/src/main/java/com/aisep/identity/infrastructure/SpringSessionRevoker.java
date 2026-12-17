package com.aisep.identity.infrastructure;

import com.aisep.identity.api.SessionRevoker;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

/** Revokes sessions through Spring Session's principal-name index (FR-USR-006, FR-AUTH-011). */
@Component
class SpringSessionRevoker implements SessionRevoker {

    private final FindByIndexNameSessionRepository<? extends Session> sessions;

    SpringSessionRevoker(FindByIndexNameSessionRepository<? extends Session> sessions) {
        this.sessions = sessions;
    }

    @Override
    public int revokeAll(UUID userId) {
        return revoke(userId, null);
    }

    @Override
    public int revokeAllExcept(UUID userId, String keepSessionId) {
        return revoke(userId, keepSessionId);
    }

    private int revoke(UUID userId, @Nullable String keep) {
        Map<String, ? extends Session> found = sessions.findByPrincipalName(userId.toString());
        int count = 0;
        for (String id : found.keySet()) {
            if (!id.equals(keep)) {
                sessions.deleteById(id);
                count++;
            }
        }
        return count;
    }
}
