package com.aisep.securitytesting.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.securitytesting.domain.ThreatModel;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ThreatModelRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Versioned STRIDE threat models (SDD 11.3), written by the Security Tester (THREAT_MODEL). */
@Service
public class ThreatModelService {

    private final JdbcSecurityStore store;
    private final BaselineQuery baselines;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    ThreatModelService(JdbcSecurityStore store, BaselineQuery baselines, AccessDecisions access, AuditRecorder audit,
            JsonMapper json, Clock clock) {
        this.store = store;
        this.baselines = baselines;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public ThreatModelRow submit(UUID actorId, UUID projectId, ThreatModel model, @Nullable String changeNote,
            @Nullable UUID sessionId) {
        access.require(AccessRequest.of(actorId, Operation.THREAT_MODEL, projectId));
        Set<String> keys = new HashSet<>();
        baselines.approved(projectId).ifPresent(b -> b.requirements().forEach(r -> keys.add(r.key())));
        List<String> problems = model.problems(keys);
        if (!problems.isEmpty()) {
            throw new Errors.BadRequest("INVALID_THREAT_MODEL", "The threat model is not valid: " + String.join("; ", problems) + ".");
        }
        store.lockProject(projectId);
        UUID id = Ids.newId();
        String note = changeNote == null ? "" : changeNote.strip();
        store.insertThreatModel(new ThreatModelRow(id, projectId, 0, json.writeValueAsString(model),
                note.length() > 2000 ? note.substring(0, 2000) : note, actorId, sessionId, clock.instant()));
        ThreatModelRow saved = store.latestThreatModel(projectId).orElseThrow();
        audit.record(AuditEvent.byUser(actorId, "THREAT_MODEL_SAVED", projectId, Map.of("version", saved.versionNo(),
                "components", model.components().size()), AuditEvent.Outcome.SUCCESS));
        return saved;
    }

    @Transactional(readOnly = true)
    public Optional<ThreatModelRow> latest(UUID projectId) {
        return store.latestThreatModel(projectId);
    }

    @Transactional(readOnly = true)
    public List<ThreatModelRow> versions(UUID projectId) {
        return store.threatModels(projectId);
    }
}
