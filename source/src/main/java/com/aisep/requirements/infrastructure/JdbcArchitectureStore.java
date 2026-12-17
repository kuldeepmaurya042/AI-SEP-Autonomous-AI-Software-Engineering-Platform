package com.aisep.requirements.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Architecture tables of the requirements module (migration V202611071000). */
@Repository
public class JdbcArchitectureStore {

    public record ArtifactVersion(UUID artifactId, String artifactType, int versionNo, String title, String content,
            String basisJson, String inputsJson, String changeNote, UUID createdBy, @Nullable UUID agentSessionId,
            Instant createdAt) {}

    public record DiagramRow(UUID id, String diagramKey, int versionNo, @Nullable String artifactType, String title,
            String format, String source, UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    public record AdrRow(UUID id, String adrKey, int versionNo, String title, String status, String context, String decision,
            String alternatives, String consequences, @Nullable String supersedes, String requirementKeysJson,
            UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    public record ChangeRequestRow(UUID id, UUID projectId, String acrKey, String title, String description,
            String affectedJson, String status, @Nullable String resolution, UUID proposedBy,
            @Nullable UUID agentSessionId, @Nullable UUID resolvedBy, Instant createdAt, @Nullable Instant resolvedAt) {}

    private final JdbcClient jdbc;

    JdbcArchitectureStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static ArtifactVersion artifact(ResultSet rs, int n) throws SQLException {
        return new ArtifactVersion(rs.getObject("artifact_id", UUID.class), rs.getString("artifact_type"),
                rs.getInt("version_no"), rs.getString("title"), rs.getString("content"), rs.getString("basis"),
                rs.getString("inputs"), rs.getString("change_note"), rs.getObject("created_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), instant(rs, "created_at"));
    }

    private static final String ARTIFACT_SELECT = """
            SELECT a.id AS artifact_id, a.artifact_type, v.version_no, v.title, v.content, v.basis::text AS basis,
                   v.inputs::text AS inputs, v.change_note, v.created_by, v.agent_session_id, v.created_at
            FROM architecture_artifacts a JOIN architecture_artifact_versions v ON v.artifact_id = a.id
            """;

    /** Adds a version of the artifact, creating the artifact on first submission. Returns the version number. */
    public int addArtifactVersion(UUID projectId, String type, String title, String content, String basisJson,
            String inputsJson, String changeNote, UUID createdBy, @Nullable UUID sessionId, Instant now) {
        UUID artifactId = jdbc.sql("""
                        INSERT INTO architecture_artifacts (id, project_id, artifact_type, current_version, created_at, updated_at)
                        VALUES (:id, :p, :t, 0, :now, :now)
                        ON CONFLICT (project_id, artifact_type) DO UPDATE SET updated_at = :now
                        RETURNING id
                        """)
                .param("id", UUID.randomUUID()).param("p", projectId).param("t", type).param("now", ts(now))
                .query(UUID.class).single();
        int version = jdbc.sql("UPDATE architecture_artifacts SET current_version = current_version + 1 WHERE id = :id RETURNING current_version")
                .param("id", artifactId).query(Integer.class).single();
        jdbc.sql("""
                        INSERT INTO architecture_artifact_versions (id, artifact_id, version_no, title, content, basis, inputs,
                            change_note, created_by, agent_session_id, created_at)
                        VALUES (:id, :a, :v, :title, :content, CAST(:basis AS jsonb), CAST(:inputs AS jsonb), :note, :by, :s, :now)
                        """)
                .param("id", UUID.randomUUID()).param("a", artifactId).param("v", version).param("title", title)
                .param("content", content).param("basis", basisJson).param("inputs", inputsJson).param("note", changeNote)
                .param("by", createdBy).param("s", sessionId).param("now", ts(now)).update();
        return version;
    }

    public List<ArtifactVersion> currentArtifacts(UUID projectId) {
        return jdbc.sql(ARTIFACT_SELECT + " WHERE a.project_id = :p AND v.version_no = a.current_version ORDER BY a.artifact_type")
                .param("p", projectId).query(JdbcArchitectureStore::artifact).list();
    }

    public List<ArtifactVersion> artifactVersions(UUID projectId, String type) {
        return jdbc.sql(ARTIFACT_SELECT + " WHERE a.project_id = :p AND a.artifact_type = :t ORDER BY v.version_no DESC")
                .param("p", projectId).param("t", type).query(JdbcArchitectureStore::artifact).list();
    }

    public int addDiagram(UUID projectId, String key, @Nullable String artifactType, String title, String format, String source,
            UUID createdBy, @Nullable UUID sessionId, Instant now) {
        int version = jdbc.sql("SELECT COALESCE(MAX(version_no), 0) + 1 FROM architecture_diagrams WHERE project_id = :p AND diagram_key = :k")
                .param("p", projectId).param("k", key).query(Integer.class).single();
        jdbc.sql("""
                        INSERT INTO architecture_diagrams (id, project_id, diagram_key, version_no, artifact_type, title, format,
                            source, created_by, agent_session_id, created_at)
                        VALUES (:id, :p, :k, :v, :t, :title, :f, :src, :by, :s, :now)
                        """)
                .param("id", UUID.randomUUID()).param("p", projectId).param("k", key).param("v", version)
                .param("t", artifactType).param("title", title).param("f", format).param("src", source)
                .param("by", createdBy).param("s", sessionId).param("now", ts(now)).update();
        return version;
    }

    private static DiagramRow diagram(ResultSet rs, int n) throws SQLException {
        return new DiagramRow(rs.getObject("id", UUID.class), rs.getString("diagram_key"), rs.getInt("version_no"),
                rs.getString("artifact_type"), rs.getString("title"), rs.getString("format"), rs.getString("source"),
                rs.getObject("created_by", UUID.class), rs.getObject("agent_session_id", UUID.class), instant(rs, "created_at"));
    }

    /** The newest version of every diagram. */
    public List<DiagramRow> currentDiagrams(UUID projectId) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (diagram_key) * FROM architecture_diagrams WHERE project_id = :p
                        ORDER BY diagram_key, version_no DESC
                        """).param("p", projectId).query(JdbcArchitectureStore::diagram).list();
    }

    public int addAdr(UUID projectId, String key, String title, String status, String context, String decision,
            String alternatives, String consequences, @Nullable String supersedes, String requirementKeysJson,
            UUID createdBy, @Nullable UUID sessionId, Instant now) {
        int version = jdbc.sql("SELECT COALESCE(MAX(version_no), 0) + 1 FROM architecture_decisions WHERE project_id = :p AND adr_key = :k")
                .param("p", projectId).param("k", key).query(Integer.class).single();
        jdbc.sql("""
                        INSERT INTO architecture_decisions (id, project_id, adr_key, version_no, title, status, context, decision,
                            alternatives, consequences, supersedes, requirement_keys, created_by, agent_session_id, created_at)
                        VALUES (:id, :p, :k, :v, :title, :status, :ctx, :dec, :alt, :cons, :sup, CAST(:keys AS jsonb), :by, :s, :now)
                        """)
                .param("id", UUID.randomUUID()).param("p", projectId).param("k", key).param("v", version)
                .param("title", title).param("status", status).param("ctx", context).param("dec", decision)
                .param("alt", alternatives).param("cons", consequences).param("sup", supersedes).param("keys", requirementKeysJson)
                .param("by", createdBy).param("s", sessionId).param("now", ts(now)).update();
        return version;
    }

    public int nextAdrNumber(UUID projectId) {
        return jdbc.sql("""
                        SELECT COALESCE(MAX(CAST(substring(adr_key FROM 5) AS INT)), 0) + 1 FROM architecture_decisions
                        WHERE project_id = :p AND adr_key ~ '^ADR-[0-9]+$'
                        """).param("p", projectId).query(Integer.class).single();
    }

    private static AdrRow adr(ResultSet rs, int n) throws SQLException {
        return new AdrRow(rs.getObject("id", UUID.class), rs.getString("adr_key"), rs.getInt("version_no"), rs.getString("title"),
                rs.getString("status"), rs.getString("context"), rs.getString("decision"), rs.getString("alternatives"),
                rs.getString("consequences"), rs.getString("supersedes"), rs.getString("requirement_keys"),
                rs.getObject("created_by", UUID.class), rs.getObject("agent_session_id", UUID.class), instant(rs, "created_at"));
    }

    /** The newest version of every ADR. */
    public List<AdrRow> currentAdrs(UUID projectId) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (adr_key) id, adr_key, version_no, title, status, context, decision, alternatives,
                               consequences, supersedes, requirement_keys::text AS requirement_keys, created_by, agent_session_id, created_at
                        FROM architecture_decisions WHERE project_id = :p ORDER BY adr_key, version_no DESC
                        """).param("p", projectId).query(JdbcArchitectureStore::adr).list();
    }

    public Optional<AdrRow> currentAdr(UUID projectId, String key) {
        return currentAdrs(projectId).stream().filter(a -> a.adrKey().equals(key)).findFirst();
    }

    public String nextChangeRequestKey(UUID projectId) {
        int n = jdbc.sql("SELECT count(*) + 1 FROM architecture_change_requests WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
        return "ACR-%03d".formatted(n);
    }

    public void insertChangeRequest(UUID id, UUID projectId, String key, String title, String description, String affectedJson,
            UUID proposedBy, @Nullable UUID sessionId, Instant now) {
        jdbc.sql("""
                        INSERT INTO architecture_change_requests (id, project_id, acr_key, title, description, affected, status,
                            proposed_by, agent_session_id, created_at)
                        VALUES (:id, :p, :k, :t, :d, CAST(:a AS jsonb), 'OPEN', :by, :s, :now)
                        """)
                .param("id", id).param("p", projectId).param("k", key).param("t", title).param("d", description)
                .param("a", affectedJson).param("by", proposedBy).param("s", sessionId).param("now", ts(now)).update();
    }

    private static ChangeRequestRow changeRequest(ResultSet rs, int n) throws SQLException {
        return new ChangeRequestRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("acr_key"),
                rs.getString("title"), rs.getString("description"), rs.getString("affected"), rs.getString("status"),
                rs.getString("resolution"), rs.getObject("proposed_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                rs.getObject("resolved_by", UUID.class), instant(rs, "created_at"), instant(rs, "resolved_at"));
    }

    public List<ChangeRequestRow> changeRequests(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, project_id, acr_key, title, description, affected::text AS affected, status, resolution,
                               proposed_by, agent_session_id, resolved_by, created_at, resolved_at
                        FROM architecture_change_requests WHERE project_id = :p ORDER BY created_at
                        """).param("p", projectId).query(JdbcArchitectureStore::changeRequest).list();
    }

    public boolean resolveChangeRequest(UUID projectId, String key, String status, String resolution, UUID by, Instant now) {
        return jdbc.sql("""
                        UPDATE architecture_change_requests SET status = :s, resolution = :r, resolved_by = :by, resolved_at = :now
                        WHERE project_id = :p AND acr_key = :k AND status = 'OPEN'
                        """)
                .param("p", projectId).param("k", key).param("s", status).param("r", resolution).param("by", by)
                .param("now", ts(now)).update() == 1;
    }
}
