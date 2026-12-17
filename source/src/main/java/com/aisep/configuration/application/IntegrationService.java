package com.aisep.configuration.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.platform.api.SettingsService;
import com.aisep.platform.spi.ConnectionCheck;
import com.aisep.shared.Errors;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Integrations and their <em>Test connection</em> action (FR-CFG-003). The last result of each
 * check is kept, so the list shows whether an integration was verified, when and with what result.
 * An integration counts as verified only after a successful check with the current settings
 * (BR-32): changing its settings does not mark it verified.
 */
@Service
public class IntegrationService {

    static final String RESULT_KEY = "integration-check.";

    public record LastResult(String status, String detail, long elapsedMillis, Instant checkedAt, @Nullable UUID checkedBy) {}

    public record Integration(String name, String title, boolean configured, @Nullable LastResult lastCheck) {}

    private final Map<String, ConnectionCheck> checks = new LinkedHashMap<>();
    private final SettingsService settings;
    private final AuditRecorder audit;
    private final Clock clock;

    IntegrationService(List<ConnectionCheck> checkBeans, SettingsService settings, AuditRecorder audit, Clock clock) {
        checkBeans.stream().sorted(Comparator.comparing(ConnectionCheck::title)).forEach(c -> {
            if (checks.putIfAbsent(c.name(), c) != null) {
                throw new IllegalStateException("duplicate connection check " + c.name());
            }
        });
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
    }

    public List<Integration> list() {
        return checks.values().stream().map(c -> new Integration(c.name(), c.title(), c.configured(), last(c.name()))).toList();
    }

    public Integration test(String name, UUID actorId) {
        ConnectionCheck check = checks.get(name);
        if (check == null) {
            throw new Errors.NotFound("Integration " + name);
        }
        ConnectionCheck.Result result;
        if (!check.configured()) {
            result = new ConnectionCheck.Result(ConnectionCheck.Status.NOT_CONFIGURED, check.title() + " is not configured.",
                    java.time.Duration.ZERO);
        } else {
            try {
                result = check.check();
            } catch (RuntimeException e) {
                result = ConnectionCheck.Result.failed(e.getClass().getSimpleName(), java.time.Duration.ZERO);
            }
        }
        LastResult last = new LastResult(result.status().name(), result.detail(), result.elapsed().toMillis(), clock.instant(), actorId);
        settings.put(RESULT_KEY + name, last, actorId);
        audit.record(AuditEvent.byUser(actorId, "INTEGRATION_TESTED", null,
                Map.of("integration", name, "status", result.status().name(), "elapsedMillis", result.elapsed().toMillis()),
                result.status() == ConnectionCheck.Status.FAILED ? AuditEvent.Outcome.FAILURE : AuditEvent.Outcome.SUCCESS));
        return new Integration(check.name(), check.title(), check.configured(), last);
    }

    private @Nullable LastResult last(String name) {
        return settings.get(RESULT_KEY + name, LastResult.class, null);
    }
}
