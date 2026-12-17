package com.aisep.approval.application;

import com.aisep.approval.infrastructure.JdbcApprovalStore;
import com.aisep.identity.spi.UserActivitySource;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The "Approvals" section of the admin's view of a user's activity (FR-USR-010). */
@Component
class ApprovalActivitySource implements UserActivitySource {

    private final JdbcApprovalStore store;

    ApprovalActivitySource(JdbcApprovalStore store) {
        this.store = store;
    }

    @Override
    public String key() {
        return "approvals";
    }

    @Override
    public String label() {
        return "Approvals";
    }

    @Override
    @Transactional(readOnly = true)
    public List<Item> recent(UUID userId, int limit) {
        return store.decidedBy(userId, limit).stream()
                .filter(a -> a.decidedAt() != null)
                .map(a -> new Item(a.decidedAt(), a.checkpoint() + " — " + a.decision()
                        + ("ADMIN_OVERRIDE".equals(a.decisionType()) ? " (administrator override)" : ""),
                        a.projectId(), a.id().toString()))
                .toList();
    }
}
