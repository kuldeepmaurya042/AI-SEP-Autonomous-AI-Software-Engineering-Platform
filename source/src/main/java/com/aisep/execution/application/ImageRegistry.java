package com.aisep.execution.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.ExecutionEnvironment;
import com.aisep.execution.infrastructure.JdbcExecutionStore;
import com.aisep.execution.infrastructure.JdbcExecutionStore.ImageRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin-registered sandbox images (FR-EXE-009): an image is registered by the digest the execution
 * host reports for it, and only active registered images run.
 */
@Service
public class ImageRegistry implements com.aisep.execution.api.SandboxImages {

    static final Set<String> PURPOSES = Set.of("BUILD", "TEST", "RUNTIME", "PROXY", "TOOL");

    private final JdbcExecutionStore store;
    private final ExecutionEnvironment environment;
    private final AuditRecorder audit;
    private final Clock clock;

    ImageRegistry(JdbcExecutionStore store, ExecutionEnvironment environment, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.environment = environment;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<String> activeDigest(String name) {
        return store.imageByName(name).filter(ImageRow::active).map(ImageRow::digest);
    }

    @Transactional(readOnly = true)
    public List<ImageRow> list() {
        return store.images();
    }

    @Transactional
    public ImageRow register(UUID actorId, String name, String reference, String purpose, String description) {
        if (!PURPOSES.contains(purpose)) {
            throw new Errors.BadRequest("PURPOSE_INVALID", "Purpose must be one of " + PURPOSES + ".");
        }
        if (!name.matches("[a-z][a-z0-9-]{1,40}")) {
            throw new Errors.BadRequest("NAME_INVALID", "Use 2–41 lowercase letters, digits or dashes.");
        }
        String digest = environment.imageDigest(reference)
                .orElseThrow(() -> new Errors.RuleViolation("IMAGE_NOT_FOUND", "The execution host has no image " + reference + "."));
        ImageRow row = new ImageRow(Ids.newId(), name, reference, digest, purpose, description == null ? "" : description.trim(),
                true, actorId, clock.instant());
        try {
            store.insertImage(row);
        } catch (DuplicateKeyException e) {
            throw new Errors.Conflict("IMAGE_EXISTS", "That name or digest is already registered.");
        }
        audit.record(AuditEvent.byUser(actorId, "SANDBOX_IMAGE_REGISTERED", null,
                Map.of("name", name, "reference", reference, "digest", digest, "purpose", purpose), AuditEvent.Outcome.SUCCESS));
        return row;
    }

    @Transactional
    public ImageRow setActive(UUID actorId, UUID imageId, boolean active) {
        ImageRow row = store.image(imageId).orElseThrow(() -> new Errors.NotFound("The image"));
        store.setImageActive(imageId, active);
        audit.record(AuditEvent.byUser(actorId, active ? "SANDBOX_IMAGE_ACTIVATED" : "SANDBOX_IMAGE_DEACTIVATED", null,
                Map.of("name", row.name(), "digest", row.digest()), AuditEvent.Outcome.SUCCESS));
        return store.image(imageId).orElseThrow();
    }
}
