package com.aisep.project.application;

import com.aisep.identity.spi.UserActivitySource;
import com.aisep.project.infrastructure.JdbcProjectStore;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The "Projects" section of the admin's view of a user's activity (FR-USR-010). */
@Component
class ProjectActivitySource implements UserActivitySource {

    private final JdbcProjectStore store;

    ProjectActivitySource(JdbcProjectStore store) {
        this.store = store;
    }

    @Override
    public String key() {
        return "projects";
    }

    @Override
    public String label() {
        return "Projects";
    }

    @Override
    @Transactional(readOnly = true)
    public List<Item> recent(UUID userId, int limit) {
        return store.membershipsOf(userId, limit).stream()
                .map(m -> new Item(m.addedAt(), m.name() + " (" + m.key() + ") — "
                        + m.role().name().charAt(0) + m.role().name().substring(1).toLowerCase(Locale.ROOT),
                        m.projectId(), m.key()))
                .toList();
    }
}
