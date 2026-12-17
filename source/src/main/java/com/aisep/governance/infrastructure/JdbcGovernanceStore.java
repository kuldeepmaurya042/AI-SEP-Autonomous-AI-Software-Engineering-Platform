package com.aisep.governance.infrastructure;

import com.aisep.access.api.ContentScope;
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

/** {@code optin_disclosures} and {@code project_optins} (SDD 12.2). */
@Repository
public class JdbcGovernanceStore {

    public record DisclosureRow(int version, String text, String providerMode, @Nullable UUID publishedBy, Instant publishedAt) {}

    public record OptInRow(UUID id, UUID projectId, ContentScope scope, String status, int disclosureVersion,
            UUID requestedBy, Instant requestedAt, @Nullable UUID decidedBy, @Nullable Instant decidedAt,
            @Nullable String comment) {}

    private final JdbcClient jdbc;

    JdbcGovernanceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<DisclosureRow> latestDisclosure() {
        return jdbc.sql("SELECT * FROM optin_disclosures ORDER BY version DESC LIMIT 1").query((rs, n) -> disclosure(rs)).optional();
    }

    public Optional<DisclosureRow> disclosure(int version) {
        return jdbc.sql("SELECT * FROM optin_disclosures WHERE version = :v").param("v", version)
                .query((rs, n) -> disclosure(rs)).optional();
    }

    public List<DisclosureRow> disclosures() {
        return jdbc.sql("SELECT * FROM optin_disclosures ORDER BY version DESC").query((rs, n) -> disclosure(rs)).list();
    }

    /** Inserts the next version; a transaction-scoped advisory lock serializes concurrent publishing. */
    public int publish(String text, String providerMode, UUID by, Instant at) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('optin_disclosures'))").query((rs, n) -> 1).list();
        int next = jdbc.sql("SELECT COALESCE(max(version), 0) + 1 FROM optin_disclosures").query(Integer.class).single();
        jdbc.sql("INSERT INTO optin_disclosures (version, text, provider_mode, published_by, published_at) VALUES (:v, :t, :m, :b, :at)")
                .param("v", next).param("t", text).param("m", providerMode).param("b", by).param("at", Timestamp.from(at)).update();
        return next;
    }

    public List<OptInRow> optIns(UUID projectId) {
        return jdbc.sql("SELECT * FROM project_optins WHERE project_id = :p ORDER BY scope").param("p", projectId)
                .query((rs, n) -> optIn(rs)).list();
    }

    public Optional<OptInRow> lockOptIn(UUID projectId, ContentScope scope) {
        return jdbc.sql("SELECT * FROM project_optins WHERE project_id = :p AND scope = :s FOR UPDATE")
                .param("p", projectId).param("s", scope.name()).query((rs, n) -> optIn(rs)).optional();
    }

    public Optional<OptInRow> lockOptIn(UUID id) {
        return jdbc.sql("SELECT * FROM project_optins WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> optIn(rs)).optional();
    }

    public void upsertRequest(UUID id, UUID projectId, ContentScope scope, int disclosureVersion, UUID by, Instant at) {
        jdbc.sql("""
                        INSERT INTO project_optins (id, project_id, scope, status, disclosure_version, requested_by, requested_at)
                        VALUES (:id, :p, :s, 'REQUESTED', :v, :by, :at)
                        ON CONFLICT ON CONSTRAINT ux_project_optins DO UPDATE SET status = 'REQUESTED',
                            disclosure_version = EXCLUDED.disclosure_version, requested_by = EXCLUDED.requested_by,
                            requested_at = EXCLUDED.requested_at, decided_by = NULL, decided_at = NULL, comment = NULL,
                            version = project_optins.version + 1
                        """)
                .param("id", id).param("p", projectId).param("s", scope.name()).param("v", disclosureVersion)
                .param("by", by).param("at", Timestamp.from(at)).update();
    }

    public void decide(UUID id, String status, UUID by, Instant at, @Nullable String comment) {
        jdbc.sql("""
                        UPDATE project_optins SET status = :st, decided_by = :by, decided_at = :at, comment = :c,
                            version = version + 1 WHERE id = :id
                        """)
                .param("st", status).param("by", by).param("at", Timestamp.from(at)).param("c", comment).param("id", id).update();
    }

    public List<OptInRow> byStatus(@Nullable String status, int limit) {
        return jdbc.sql("SELECT * FROM project_optins WHERE (CAST(:st AS TEXT) IS NULL OR status = :st)"
                        + " ORDER BY CASE status WHEN 'REQUESTED' THEN 0 ELSE 1 END, requested_at DESC LIMIT :l")
                .param("st", status).param("l", limit).query((rs, n) -> optIn(rs)).list();
    }

    public long approvedCount(UUID projectId, List<ContentScope> scopes) {
        return jdbc.sql("SELECT count(*) FROM project_optins WHERE project_id = :p AND status = 'APPROVED' AND scope = ANY(:s)")
                .param("p", projectId).param("s", scopes.stream().map(Enum::name).toArray(String[]::new))
                .query(Long.class).single();
    }

    private static DisclosureRow disclosure(ResultSet rs) throws SQLException {
        return new DisclosureRow(rs.getInt("version"), rs.getString("text"), rs.getString("provider_mode"),
                rs.getObject("published_by", UUID.class), rs.getTimestamp("published_at").toInstant());
    }

    private static OptInRow optIn(ResultSet rs) throws SQLException {
        Timestamp decided = rs.getTimestamp("decided_at");
        return new OptInRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                ContentScope.valueOf(rs.getString("scope")), rs.getString("status"), rs.getInt("disclosure_version"),
                rs.getObject("requested_by", UUID.class), rs.getTimestamp("requested_at").toInstant(),
                rs.getObject("decided_by", UUID.class), decided == null ? null : decided.toInstant(), rs.getString("comment"));
    }
}
