package com.aisep.traceability.infrastructure;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.aisep.traceability.api.TraceQuery.LinkView;

/** Persistence of trace links. */
@Repository
public class JdbcTraceStore {

    private static java.sql.@Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : java.sql.Timestamp.from(i);
    }

    private final JdbcClient jdbc;

    JdbcTraceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<LinkView> links(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, from_type, from_id, to_type, to_id, link_type, origin, label, created_by FROM trace_links
                         WHERE project_id = :p ORDER BY from_type, from_id, to_type, to_id, link_type""")
                .param("p", projectId).query(JdbcTraceStore::link).list();
    }

    public Optional<LinkView> link(UUID id) {
        return jdbc.sql("SELECT id, from_type, from_id, to_type, to_id, link_type, origin, label, created_by FROM trace_links "
                + "WHERE id = :id").param("id", id).query(JdbcTraceStore::link).optional();
    }

    public Optional<UUID> projectOf(UUID linkId) {
        return jdbc.sql("SELECT project_id FROM trace_links WHERE id = :id").param("id", linkId).query(UUID.class).optional();
    }

    /** Inserts a link; false when the same link already exists (derived or manual). */
    public boolean insert(UUID id, UUID projectId, String fromType, String fromId, String toType, String toId, String linkType,
            String origin, String label, @Nullable UUID createdBy, Instant at) {
        return jdbc.sql("""
                        INSERT INTO trace_links (id, project_id, from_type, from_id, to_type, to_id, link_type, origin, label,
                               created_by, created_at)
                        VALUES (:id, :p, :ft, :fi, :tt, :ti, :lt, :o, :l, :by, :at)
                        ON CONFLICT ON CONSTRAINT ux_trace_links DO NOTHING""")
                .param("id", id).param("p", projectId).param("ft", fromType).param("fi", fromId).param("tt", toType)
                .param("ti", toId).param("lt", linkType).param("o", origin).param("l", label).param("by", createdBy)
                .param("at", ts(at)).update() == 1;
    }

    public int delete(UUID id) {
        return jdbc.sql("DELETE FROM trace_links WHERE id = :id").param("id", id).update();
    }

    /** Serializes refreshes of one project's derived links. */
    public void lockProject(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "trace:" + projectId).query().singleRow();
    }

    private static LinkView link(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new LinkView(rs.getObject("id", UUID.class), rs.getString("from_type"), rs.getString("from_id"),
                rs.getString("to_type"), rs.getString("to_id"), rs.getString("link_type"), rs.getString("origin"),
                rs.getString("label"), rs.getObject("created_by", UUID.class));
    }
}
