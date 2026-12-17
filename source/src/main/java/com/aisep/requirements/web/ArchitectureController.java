package com.aisep.requirements.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.requirements.application.ArchitectureService;
import com.aisep.requirements.domain.ArchitectureArtifactType;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.AdrRow;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.ArtifactVersion;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.ChangeRequestRow;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.DiagramRow;
import com.aisep.shared.Errors;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read access to the architecture (FR-ARC): current artifacts with the statements they rest on,
 * the version history of one artifact, diagram sources, ADRs and change requests. Writing happens
 * only through the Architect agent's tools, so every change carries its inputs (FR-ARC-003).
 */
@RestController
class ArchitectureController {

    record ArtifactView(String artifactType, int version, String title, String content, JsonNode basis, JsonNode inputs,
            String changeNote, UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    record AdrView(String key, int version, String title, String status, String context, String decision,
            String alternatives, String consequences, @Nullable String supersedes, JsonNode requirementKeys,
            @Nullable UUID agentSessionId, Instant createdAt) {}

    record ChangeRequestView(String key, String title, String description, JsonNode affected, String status,
            @Nullable String resolution, UUID proposedBy, @Nullable UUID agentSessionId, @Nullable UUID resolvedBy,
            Instant createdAt, @Nullable Instant resolvedAt) {}

    private final ArchitectureService architecture;
    private final JsonMapper json;

    ArchitectureController(ArchitectureService architecture, JsonMapper json) {
        this.architecture = architecture;
        this.json = json;
    }

    private ArtifactView view(ArtifactVersion a) {
        return new ArtifactView(a.artifactType(), a.versionNo(), a.title(), a.content(), json.readTree(a.basisJson()),
                json.readTree(a.inputsJson()), a.changeNote(), a.createdBy(), a.agentSessionId(), a.createdAt());
    }

    private AdrView view(AdrRow a) {
        return new AdrView(a.adrKey(), a.versionNo(), a.title(), a.status(), a.context(), a.decision(), a.alternatives(),
                a.consequences(), a.supersedes(), json.readTree(a.requirementKeysJson()), a.agentSessionId(), a.createdAt());
    }

    private ChangeRequestView view(ChangeRequestRow c) {
        return new ChangeRequestView(c.acrKey(), c.title(), c.description(), json.readTree(c.affectedJson()), c.status(),
                c.resolution(), c.proposedBy(), c.agentSessionId(), c.resolvedBy(), c.createdAt(), c.resolvedAt());
    }

    @GetMapping("/api/v1/projects/{id}/architecture")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    Map<String, Object> architecture(@PathVariable UUID id) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("artifactTypes", List.of(ArchitectureArtifactType.values()));
        m.put("artifacts", architecture.artifacts(id).stream().map(this::view).toList());
        List<DiagramRow> diagrams = architecture.diagrams(id);
        m.put("diagrams", diagrams);
        m.put("adrs", architecture.adrs(id).stream().map(this::view).toList());
        m.put("changeRequests", architecture.changeRequests(id).stream().map(this::view).toList());
        m.put("packageHash", architecture.artifactCount(id) == 0 ? null : architecture.packageHash(id));
        return m;
    }

    @GetMapping("/api/v1/projects/{id}/architecture/artifacts/{type}/versions")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    List<ArtifactView> versions(@PathVariable UUID id, @PathVariable String type) {
        ArchitectureArtifactType t;
        try {
            t = ArchitectureArtifactType.valueOf(type);
        } catch (IllegalArgumentException e) {
            throw new Errors.NotFound("The artifact type");
        }
        return architecture.versions(id, t).stream().map(this::view).toList();
    }
}
