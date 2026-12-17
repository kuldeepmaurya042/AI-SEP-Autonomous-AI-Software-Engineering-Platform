package com.aisep.platform.infrastructure.health;

import com.aisep.platform.api.ArtifactStore;
import java.io.ByteArrayInputStream;
import java.util.UUID;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/** Readiness check: the artifact storage directory accepts writes (NFR-REL-05, ERR-11). */
@Component("storage")
class StorageHealthIndicator implements HealthIndicator {

    private final ArtifactStore store;

    StorageHealthIndicator(ArtifactStore store) {
        this.store = store;
    }

    @Override
    public Health health() {
        String probe = "tmp/health-" + UUID.randomUUID();
        try {
            store.store(probe, new ByteArrayInputStream(new byte[] {1}), 1);
            store.deleteMutable(probe);
            return Health.up().build();
        } catch (RuntimeException e) {
            return Health.down().withDetail("reason", "storage not writable").build();
        }
    }
}
