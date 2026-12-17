package com.aisep.project.infrastructure;

import com.aisep.access.api.ProjectRole;
import com.aisep.project.api.AutonomyMode;
import com.aisep.project.api.ProjectState;
import com.aisep.project.api.RepositoryMode;
import com.aisep.project.api.Stage;
import com.aisep.shared.PageResult;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for projects, members, settings and ownership transfers (SDD 12.2). */
@Repository
public class JdbcProjectStore {

    public record ProjectRow(UUID id, String key, String name, String description, UUID ownerId, ProjectState state,
            @Nullable ProjectState previousState, AutonomyMode autonomyMode, RepositoryMode repositoryMode,
            UUID createdBy, @Nullable Instant archivedAt, Instant createdAt, Instant updatedAt, long version) {}

    public record SettingsRow(UUID projectId, Set<Stage> targetScope, String buildCommandsJson, String testCommandsJson,
            int cycleLimit, long version) {}

    public record MemberRow(UUID projectId, UUID userId, ProjectRole role, UUID addedBy, Instant addedAt) {}

    public record TransferRow(UUID id, UUID projectId, UUID fromUser, UUID toUser, String status,
            @Nullable String adminJustification, Instant createdAt, @Nullable Instant decidedAt) {}

    private final JdbcClient jdbc;

    JdbcProjectStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // Projects ------------------------------------------------------------------------------

    public void insert(ProjectRow p) {
        jdbc.sql("""
                        INSERT INTO projects (id, key, name, description, owner_id, state, autonomy_mode, repository_mode,
                            created_by, created_at, updated_at)
                        VALUES (:id, :key, :name, :description, :owner, :state, :mode, :repo, :createdBy, :at, :at)
                        """)
                .param("id", p.id()).param("key", p.key()).param("name", p.name()).param("description", p.description())
                .param("owner", p.ownerId()).param("state", p.state().name()).param("mode", p.autonomyMode().name())
                .param("repo", p.repositoryMode().name()).param("createdBy", p.createdBy())
                .param("at", Timestamp.from(p.createdAt()))
                .update();
    }

    public boolean keyExists(String key) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM projects WHERE key = :key)").param("key", key)
                .query(Boolean.class).single();
    }

    public Optional<ProjectRow> find(UUID id) {
        return jdbc.sql("SELECT * FROM projects WHERE id = :id").param("id", id).query((rs, n) -> project(rs)).optional();
    }

    public Optional<ProjectRow> lock(UUID id) {
        return jdbc.sql("SELECT * FROM projects WHERE id = :id FOR UPDATE").param("id", id)
                .query((rs, n) -> project(rs)).optional();
    }

    /** Projects visible to the user: memberships, or all for an administrator (FR-PRJ-003). */
    public PageResult<ProjectRow> list(UUID userId, boolean all, @Nullable String text, boolean includeArchived,
            int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        Map<String, Object> params = new HashMap<>();
        if (!all) {
            where.append(" AND EXISTS (SELECT 1 FROM project_members m WHERE m.project_id = p.id AND m.user_id = :user)");
            params.put("user", userId);
        }
        if (!includeArchived) {
            where.append(" AND p.state <> 'ARCHIVED'");
        }
        if (text != null && !text.isBlank()) {
            where.append(" AND (lower(p.name) LIKE :text ESCAPE '\\' OR lower(p.key) LIKE :text ESCAPE '\\')");
            params.put("text", "%" + text.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%")
                    .replace("_", "\\_") + "%");
        }
        long total = jdbc.sql("SELECT count(*) FROM projects p" + where).params(params).query(Long.class).single();
        List<ProjectRow> items = jdbc.sql("SELECT p.* FROM projects p" + where
                        + " ORDER BY p.updated_at DESC, p.id LIMIT :limit OFFSET :offset")
                .params(params).param("limit", size).param("offset", (long) page * size)
                .query((rs, n) -> project(rs)).list();
        return new PageResult<>(items, page, size, total);
    }

    public boolean updateDetails(UUID id, long version, String name, String description, AutonomyMode mode,
            RepositoryMode repo) {
        return jdbc.sql("""
                        UPDATE projects SET name = :name, description = :description, autonomy_mode = :mode,
                            repository_mode = :repo, updated_at = now(), version = version + 1
                        WHERE id = :id AND version = :version
                        """)
                .param("name", name).param("description", description).param("mode", mode.name())
                .param("repo", repo.name()).param("id", id).param("version", version)
                .update() == 1;
    }

    public void setState(UUID id, ProjectState state, @Nullable ProjectState previous) {
        jdbc.sql("""
                        UPDATE projects SET state = :state, previous_state = :previous,
                            archived_at = CASE WHEN :state = 'ARCHIVED' THEN now() ELSE NULL END,
                            updated_at = now(), version = version + 1
                        WHERE id = :id
                        """)
                .param("state", state.name()).param("previous", previous == null ? null : previous.name())
                .param("id", id).update();
    }

    public void setOwner(UUID id, UUID ownerId) {
        jdbc.sql("UPDATE projects SET owner_id = :owner, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("owner", ownerId).param("id", id).update();
    }

    public List<UUID> inStates(java.util.Collection<String> states) {
        if (states.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT id FROM projects WHERE state IN (:s) ORDER BY created_at").param("s", states).query(UUID.class)
                .list();
    }

    /** The user's memberships in projects that exist, oldest project first. */
    public java.util.Map<UUID, ProjectRole> membershipsOf(UUID userId) {
        java.util.Map<UUID, ProjectRole> m = new java.util.LinkedHashMap<>();
        jdbc.sql("SELECT m.project_id, m.role FROM project_members m JOIN projects p ON p.id = m.project_id"
                        + " WHERE m.user_id = :u ORDER BY p.created_at")
                .param("u", userId)
                .query((rs, n) -> m.put(rs.getObject(1, UUID.class), ProjectRole.valueOf(rs.getString(2)))).list();
        return m;
    }

    public List<UUID> ownedActive(UUID ownerId) {
        return jdbc.sql("SELECT id FROM projects WHERE owner_id = :owner AND state NOT IN ('FROZEN','ARCHIVED')")
                .param("owner", ownerId).query(UUID.class).list();
    }

    public void delete(UUID id) {
        jdbc.sql("DELETE FROM projects WHERE id = :id").param("id", id).update();
    }

    // Settings ------------------------------------------------------------------------------

    public void insertSettings(UUID projectId, Set<Stage> scope) {
        jdbc.sql("INSERT INTO project_settings (project_id, target_scope, updated_at) VALUES (:id, :scope, now())")
                .param("id", projectId).param("scope", names(scope)).update();
    }

    public Optional<SettingsRow> settings(UUID projectId) {
        return jdbc.sql("SELECT * FROM project_settings WHERE project_id = :id").param("id", projectId)
                .query((rs, n) -> new SettingsRow(rs.getObject("project_id", UUID.class), stages(rs.getArray("target_scope")),
                        rs.getString("build_commands"), rs.getString("test_commands"), rs.getInt("cycle_limit"),
                        rs.getLong("version")))
                .optional();
    }

    public boolean updateSettings(UUID projectId, long version, Set<Stage> scope, String buildJson, String testJson,
            int cycleLimit) {
        return jdbc.sql("""
                        UPDATE project_settings SET target_scope = :scope, build_commands = CAST(:build AS jsonb),
                            test_commands = CAST(:test AS jsonb), cycle_limit = :cycle, updated_at = now(),
                            version = version + 1
                        WHERE project_id = :id AND version = :version
                        """)
                .param("scope", names(scope)).param("build", buildJson).param("test", testJson)
                .param("cycle", cycleLimit).param("id", projectId).param("version", version)
                .update() == 1;
    }

    // Members -------------------------------------------------------------------------------

    public Optional<ProjectRole> roleOf(UUID projectId, UUID userId) {
        return jdbc.sql("SELECT role FROM project_members WHERE project_id = :p AND user_id = :u")
                .param("p", projectId).param("u", userId)
                .query(String.class).optional().map(ProjectRole::valueOf);
    }

    public List<MemberRow> members(UUID projectId) {
        return jdbc.sql("SELECT * FROM project_members WHERE project_id = :p ORDER BY CASE role WHEN 'OWNER' THEN 0"
                        + " WHEN 'CONTRIBUTOR' THEN 1 ELSE 2 END, added_at")
                .param("p", projectId)
                .query((rs, n) -> new MemberRow(rs.getObject("project_id", UUID.class), rs.getObject("user_id", UUID.class),
                        ProjectRole.valueOf(rs.getString("role")), rs.getObject("added_by", UUID.class),
                        rs.getTimestamp("added_at").toInstant()))
                .list();
    }

    /** A user's memberships with project key and name, newest first (admin activity view). */
    public record Membership(UUID projectId, String key, String name, ProjectRole role, Instant addedAt) {}

    public List<Membership> membershipsOf(UUID userId, int limit) {
        return jdbc.sql("""
                        SELECT m.project_id, p.key, p.name, m.role, m.added_at FROM project_members m
                        JOIN projects p ON p.id = m.project_id WHERE m.user_id = :u ORDER BY m.added_at DESC LIMIT :limit
                        """)
                .param("u", userId).param("limit", limit)
                .query((rs, n) -> new Membership(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        ProjectRole.valueOf(rs.getString(4)), rs.getTimestamp(5).toInstant()))
                .list();
    }

    public Map<UUID, ProjectRole> rolesOf(UUID userId) {
        Map<UUID, ProjectRole> result = new HashMap<>();
        jdbc.sql("SELECT project_id, role FROM project_members WHERE user_id = :u").param("u", userId)
                .query((rs, n) -> result.put(rs.getObject(1, UUID.class), ProjectRole.valueOf(rs.getString(2)))).list();
        return result;
    }

    public void insertMember(UUID projectId, UUID userId, ProjectRole role, UUID addedBy) {
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role, added_by, added_at) VALUES (:p, :u, :r, :by, now())")
                .param("p", projectId).param("u", userId).param("r", role.name()).param("by", addedBy).update();
    }

    public void setMemberRole(UUID projectId, UUID userId, ProjectRole role) {
        jdbc.sql("UPDATE project_members SET role = :r WHERE project_id = :p AND user_id = :u")
                .param("r", role.name()).param("p", projectId).param("u", userId).update();
    }

    public boolean deleteMember(UUID projectId, UUID userId) {
        return jdbc.sql("DELETE FROM project_members WHERE project_id = :p AND user_id = :u AND role <> 'OWNER'")
                .param("p", projectId).param("u", userId).update() == 1;
    }

    // Ownership transfers -------------------------------------------------------------------

    public void insertTransfer(UUID id, UUID projectId, UUID from, UUID to, String status,
            @Nullable String justification, boolean decided) {
        jdbc.sql("""
                        INSERT INTO ownership_transfers (id, project_id, from_user, to_user, status, admin_justification,
                            created_at, decided_at)
                        VALUES (:id, :p, :from, :to, :status, :just, now(), CASE WHEN :decided THEN now() END)
                        """)
                .param("id", id).param("p", projectId).param("from", from).param("to", to).param("status", status)
                .param("just", justification).param("decided", decided).update();
    }

    public Optional<TransferRow> lockTransfer(UUID id) {
        return jdbc.sql("SELECT * FROM ownership_transfers WHERE id = :id FOR UPDATE").param("id", id)
                .query((rs, n) -> transfer(rs)).optional();
    }

    public Optional<TransferRow> pendingTransfer(UUID projectId) {
        return jdbc.sql("SELECT * FROM ownership_transfers WHERE project_id = :p AND status = 'PENDING'")
                .param("p", projectId).query((rs, n) -> transfer(rs)).optional();
    }

    public List<TransferRow> pendingFor(UUID userId) {
        return jdbc.sql("SELECT * FROM ownership_transfers WHERE to_user = :u AND status = 'PENDING' ORDER BY created_at")
                .param("u", userId).query((rs, n) -> transfer(rs)).list();
    }

    public void decideTransfer(UUID id, String status) {
        jdbc.sql("UPDATE ownership_transfers SET status = :s, decided_at = now() WHERE id = :id")
                .param("s", status).param("id", id).update();
    }

    public void cancelPendingTransfers(UUID projectId) {
        jdbc.sql("UPDATE ownership_transfers SET status = 'CANCELLED', decided_at = now()"
                        + " WHERE project_id = :p AND status = 'PENDING'")
                .param("p", projectId).update();
    }

    // Mapping -------------------------------------------------------------------------------

    private static ProjectRow project(ResultSet rs) throws SQLException {
        String previous = rs.getString("previous_state");
        Timestamp archived = rs.getTimestamp("archived_at");
        return new ProjectRow(rs.getObject("id", UUID.class), rs.getString("key"), rs.getString("name"),
                rs.getString("description"), rs.getObject("owner_id", UUID.class),
                ProjectState.valueOf(rs.getString("state")), previous == null ? null : ProjectState.valueOf(previous),
                AutonomyMode.valueOf(rs.getString("autonomy_mode")), RepositoryMode.valueOf(rs.getString("repository_mode")),
                rs.getObject("created_by", UUID.class), archived == null ? null : archived.toInstant(),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getLong("version"));
    }

    private static TransferRow transfer(ResultSet rs) throws SQLException {
        Timestamp decided = rs.getTimestamp("decided_at");
        return new TransferRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("from_user", UUID.class), rs.getObject("to_user", UUID.class), rs.getString("status"),
                rs.getString("admin_justification"), rs.getTimestamp("created_at").toInstant(),
                decided == null ? null : decided.toInstant());
    }

    private static String[] names(Set<Stage> scope) {
        return scope.stream().sorted().map(Stage::name).toArray(String[]::new);
    }

    private static Set<Stage> stages(@Nullable Array array) throws SQLException {
        EnumSet<Stage> result = EnumSet.noneOf(Stage.class);
        if (array != null) {
            Arrays.stream((String[]) array.getArray()).map(Stage::valueOf).forEach(result::add);
        }
        return result;
    }
}
