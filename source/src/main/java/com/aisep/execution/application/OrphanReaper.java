package com.aisep.execution.application;

import com.aisep.execution.api.ExecutionEnvironment;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Removes sandboxes and run networks left behind by a crash (FR-EXE-013). */
@Component
class OrphanReaper {

    private static final Logger log = LoggerFactory.getLogger(OrphanReaper.class);

    private final ExecutionEnvironment environment;
    private final Clock clock;

    OrphanReaper(ExecutionEnvironment environment, Clock clock) {
        this.environment = environment;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${aisep.execution.reaper-interval:5m}", fixedDelayString = "${aisep.execution.reaper-interval:5m}")
    void reap() {
        if (!environment.available()) {
            return;
        }
        int removed = environment.reapExpired(clock.instant());
        if (removed > 0) {
            log.info("Removed {} expired sandbox resources", removed);
        }
    }
}
