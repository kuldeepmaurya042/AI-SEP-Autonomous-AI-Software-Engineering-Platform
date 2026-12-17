package com.aisep.intake.infrastructure;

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

/** {@code documents}, {@code document_versions}, {@code extracted_fragments}. */
@Repository
public class JdbcIntakeStore {

    public record DocumentRow(UUID id, UUID projectId, String logicalName, int currentVersion, UUID createdBy,
            Instant createdAt, Instant updatedAt) {}

    public record VersionRow(UUID id, UUID documentId, int versionNo, String storagePath, String sha256, long sizeBytes,
            String originalFilename, String extension, String detectedType, String scanStatus, @Nullable String scanDetail,
            String parseStatus, @Nullable String parseDetail, @Nullable UUID jobId, UUID uploadedBy, Instant createdAt) {}

    public record FragmentRow(UUID id, UUID versionId, int seq, String kind, String content, String sourceRefJson,
            @Nullable Double ocrConfidence, boolean lowConfidence, boolean partial) {}

    private final JdbcClient jdbc;

    JdbcIntakeStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<DocumentRow> lockByName(UUID projectId, String name) {
        return jdbc.sql("SELECT * FROM documents WHERE project_id = :p AND lower(logical_name) = lower(:n) FOR UPDATE")
                .param("p", projectId).param("n", name).query((rs, n) -> doc(rs)).optional();
    }

    public Optional<DocumentRow> lock(UUID id) {
        return jdbc.sql("SELECT * FROM documents WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> doc(rs)).optional();
    }

    public Optional<DocumentRow> find(UUID id) {
        return jdbc.sql("SELECT * FROM documents WHERE id = :id").param("id", id).query((rs, n) -> doc(rs)).optional();
    }

    public List<DocumentRow> documents(UUID projectId) {
        return jdbc.sql("SELECT * FROM documents WHERE project_id = :p ORDER BY lower(logical_name)").param("p", projectId)
                .query((rs, n) -> doc(rs)).list();
    }

    public void insertDocument(UUID id, UUID projectId, String name, UUID by, Instant at) {
        jdbc.sql("INSERT INTO documents (id, project_id, logical_name, current_version, created_by, created_at, updated_at)"
                        + " VALUES (:id, :p, :n, 1, :by, :at, :at)")
                .param("id", id).param("p", projectId).param("n", name).param("by", by).param("at", Timestamp.from(at)).update();
    }

    public void setCurrentVersion(UUID id, int version, Instant at) {
        jdbc.sql("UPDATE documents SET current_version = :v, updated_at = :at WHERE id = :id")
                .param("v", version).param("at", Timestamp.from(at)).param("id", id).update();
    }

    public int nextVersion(UUID documentId) {
        return jdbc.sql("SELECT COALESCE(max(version_no), 0) + 1 FROM document_versions WHERE document_id = :d")
                .param("d", documentId).query(Integer.class).single();
    }

    public long projectBytes(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(sum(v.size_bytes), 0) FROM document_versions v JOIN documents d ON d.id = v.document_id"
                        + " WHERE d.project_id = :p")
                .param("p", projectId).query(Long.class).single();
    }

    public void insertVersion(VersionRow v) {
        jdbc.sql("""
                        INSERT INTO document_versions (id, document_id, version_no, storage_path, sha256, size_bytes, original_filename,
                            extension, detected_type, scan_status, scan_detail, parse_status, parse_detail, uploaded_by, created_at)
                        VALUES (:id, :d, :v, :p, :s, :z, :f, :e, :t, :ss, :sd, :ps, :pd, :by, :at)
                        """)
                .param("id", v.id()).param("d", v.documentId()).param("v", v.versionNo()).param("p", v.storagePath())
                .param("s", v.sha256()).param("z", v.sizeBytes()).param("f", v.originalFilename()).param("e", v.extension())
                .param("t", v.detectedType()).param("ss", v.scanStatus()).param("sd", v.scanDetail())
                .param("ps", v.parseStatus()).param("pd", v.parseDetail()).param("by", v.uploadedBy())
                .param("at", Timestamp.from(v.createdAt())).update();
    }

    public void setParse(UUID versionId, String status, @Nullable String detail) {
        jdbc.sql("UPDATE document_versions SET parse_status = :s, parse_detail = :d WHERE id = :id")
                .param("s", status).param("d", detail).param("id", versionId).update();
    }

    public void setJob(UUID versionId, UUID jobId) {
        jdbc.sql("UPDATE document_versions SET job_id = :j WHERE id = :id").param("j", jobId).param("id", versionId).update();
    }

    public Optional<VersionRow> version(UUID id) {
        return jdbc.sql("SELECT * FROM document_versions WHERE id = :id").param("id", id).query((rs, n) -> version(rs)).optional();
    }

    public Optional<VersionRow> version(UUID documentId, int versionNo) {
        return jdbc.sql("SELECT * FROM document_versions WHERE document_id = :d AND version_no = :v")
                .param("d", documentId).param("v", versionNo).query((rs, n) -> version(rs)).optional();
    }

    public List<VersionRow> versions(UUID documentId) {
        return jdbc.sql("SELECT * FROM document_versions WHERE document_id = :d ORDER BY version_no DESC").param("d", documentId)
                .query((rs, n) -> version(rs)).list();
    }

    public void deleteFragments(UUID versionId) {
        jdbc.sql("DELETE FROM extracted_fragments WHERE document_version_id = :v").param("v", versionId).update();
    }

    public void insertFragment(FragmentRow f) {
        jdbc.sql("""
                        INSERT INTO extracted_fragments (id, document_version_id, seq, kind, content, source_ref, ocr_confidence,
                            low_confidence, partial) VALUES (:id, :v, :s, :k, :c, CAST(:r AS JSONB), :conf, :low, :partial)
                        """)
                .param("id", f.id()).param("v", f.versionId()).param("s", f.seq()).param("k", f.kind()).param("c", f.content())
                .param("r", f.sourceRefJson()).param("conf", f.ocrConfidence()).param("low", f.lowConfidence())
                .param("partial", f.partial()).update();
    }

    public List<FragmentRow> fragments(UUID versionId) {
        return jdbc.sql("SELECT * FROM extracted_fragments WHERE document_version_id = :v ORDER BY seq").param("v", versionId)
                .query((rs, n) -> new FragmentRow(rs.getObject("id", UUID.class), versionId, rs.getInt("seq"), rs.getString("kind"),
                        rs.getString("content"), rs.getString("source_ref"),
                        rs.getBigDecimal("ocr_confidence") == null ? null : rs.getBigDecimal("ocr_confidence").doubleValue(),
                        rs.getBoolean("low_confidence"), rs.getBoolean("partial")))
                .list();
    }

    public Optional<UUID> projectOf(UUID documentId) {
        return jdbc.sql("SELECT project_id FROM documents WHERE id = :id").param("id", documentId).query(UUID.class).optional();
    }

    private static DocumentRow doc(ResultSet rs) throws SQLException {
        return new DocumentRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("logical_name"),
                rs.getInt("current_version"), rs.getObject("created_by", UUID.class), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private static VersionRow version(ResultSet rs) throws SQLException {
        return new VersionRow(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class), rs.getInt("version_no"),
                rs.getString("storage_path"), rs.getString("sha256"), rs.getLong("size_bytes"), rs.getString("original_filename"),
                rs.getString("extension"), rs.getString("detected_type"), rs.getString("scan_status"), rs.getString("scan_detail"),
                rs.getString("parse_status"), rs.getString("parse_detail"), rs.getObject("job_id", UUID.class),
                rs.getObject("uploaded_by", UUID.class), rs.getTimestamp("created_at").toInstant());
    }
}
