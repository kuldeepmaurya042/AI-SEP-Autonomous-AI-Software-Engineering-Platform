package com.aisep.documents.infrastructure;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistence of templates, generated documents, their versions and files, and section narrative. */
@Repository
public class JdbcDocumentStore {

    public record TemplateRow(UUID id, @Nullable String documentType, String format, int versionNo, String storagePath,
            String sha256, long sizeBytes, String status, String note, @Nullable UUID uploadedBy, Instant createdAt) {}

    public record DocumentRow(UUID id, UUID projectId, String documentType, String docNumber, String title, int currentVersion,
            Instant createdAt, Instant updatedAt) {}

    public record VersionRow(UUID id, UUID documentId, UUID projectId, int versionNo, String status, String modelJson,
            String inputsJson, @Nullable Integer baselineNo, @Nullable String commitSha, String evidenceJson, String adrJson,
            int missingEvidence, @Nullable String reviewReason, @Nullable UUID approvalId, String renderRunsJson,
            String renderDetail, String contentHash, String ownerRole, String changeNote, String formatsJson,
            @Nullable UUID jobId, UUID generatedBy, @Nullable UUID agentSessionId, Instant createdAt,
            @Nullable Instant completedAt) {}

    public record FileRow(UUID id, UUID versionId, String format, String fileName, String contentType, String storagePath,
            String sha256, long sizeBytes, Instant createdAt) {}

    public record ProseRow(UUID id, UUID projectId, String documentType, String sectionKey, String text, String sourcesJson,
            UUID writtenBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    private static final String VERSION_COLUMNS = """
            id, document_id, project_id, version_no, status, model::text AS model, inputs::text AS inputs, baseline_no,
            commit_sha, evidence_ids::text AS evidence_ids, adr_ids::text AS adr_ids, missing_evidence, review_reason,
            approval_id, render_runs::text AS render_runs, render_detail, content_hash, owner_role, change_note,
            formats::text AS formats, job_id, generated_by, agent_session_id, created_at, completed_at""";

    private static java.sql.@Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : java.sql.Timestamp.from(i);
    }

    private final JdbcClient jdbc;

    JdbcDocumentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // --- templates

    public List<TemplateRow> templates() {
        return jdbc.sql("SELECT * FROM document_templates ORDER BY COALESCE(document_type, ''), format, version_no DESC")
                .query(JdbcDocumentStore::template).list();
    }

    /** The active template for the type and format, falling back to the active default (type NULL). */
    public Optional<TemplateRow> activeTemplate(String documentType, String format) {
        return jdbc.sql("""
                        SELECT * FROM document_templates
                         WHERE format = :f AND status = 'ACTIVE' AND (document_type = :t OR document_type IS NULL)
                         ORDER BY document_type NULLS LAST LIMIT 1""")
                .param("f", format).param("t", documentType).query(JdbcDocumentStore::template).optional();
    }

    public Optional<TemplateRow> template(UUID id) {
        return jdbc.sql("SELECT * FROM document_templates WHERE id = :id").param("id", id)
                .query(JdbcDocumentStore::template).optional();
    }

    public int nextTemplateVersion(@Nullable String documentType, String format) {
        return jdbc.sql("""
                        SELECT COALESCE(MAX(version_no), 0) + 1 FROM document_templates
                         WHERE COALESCE(document_type, '*') = COALESCE(:t, '*') AND format = :f""")
                .param("t", documentType).param("f", format).query(Integer.class).single();
    }

    public void insertTemplate(TemplateRow t) {
        jdbc.sql("""
                        INSERT INTO document_templates (id, document_type, format, version_no, storage_path, sha256, size_bytes,
                               status, note, uploaded_by, created_at)
                        VALUES (:id, :t, :f, :v, :p, :sha, :size, :s, :note, :by, :at)""")
                .param("id", t.id()).param("t", t.documentType()).param("f", t.format()).param("v", t.versionNo())
                .param("p", t.storagePath()).param("sha", t.sha256()).param("size", t.sizeBytes()).param("s", t.status())
                .param("note", t.note()).param("by", t.uploadedBy()).param("at", ts(t.createdAt())).update();
    }

    /** Makes one template version the active one of its type and format. */
    public void activateTemplate(TemplateRow t) {
        jdbc.sql("""
                        UPDATE document_templates SET status = 'INACTIVE'
                         WHERE COALESCE(document_type, '*') = COALESCE(:t, '*') AND format = :f AND status = 'ACTIVE'""")
                .param("t", t.documentType()).param("f", t.format()).update();
        jdbc.sql("UPDATE document_templates SET status = 'ACTIVE' WHERE id = :id").param("id", t.id()).update();
    }

    public void deactivateTemplate(UUID id) {
        jdbc.sql("UPDATE document_templates SET status = 'INACTIVE' WHERE id = :id").param("id", id).update();
    }

    private static TemplateRow template(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new TemplateRow(rs.getObject("id", UUID.class), rs.getString("document_type"), rs.getString("format"),
                rs.getInt("version_no"), rs.getString("storage_path"), rs.getString("sha256"), rs.getLong("size_bytes"),
                rs.getString("status"), rs.getString("note"), rs.getObject("uploaded_by", UUID.class),
                rs.getTimestamp("created_at").toInstant());
    }

    // --- documents and versions

    public List<DocumentRow> documents(UUID projectId) {
        return jdbc.sql("SELECT * FROM generated_documents WHERE project_id = :p ORDER BY doc_number").param("p", projectId)
                .query(JdbcDocumentStore::document).list();
    }

    public Optional<DocumentRow> document(UUID id) {
        return jdbc.sql("SELECT * FROM generated_documents WHERE id = :id").param("id", id).query(JdbcDocumentStore::document)
                .optional();
    }

    public Optional<DocumentRow> documentForUpdate(UUID projectId, String type) {
        return jdbc.sql("SELECT * FROM generated_documents WHERE project_id = :p AND document_type = :t FOR UPDATE")
                .param("p", projectId).param("t", type).query(JdbcDocumentStore::document).optional();
    }

    public void insertDocument(DocumentRow d) {
        jdbc.sql("""
                        INSERT INTO generated_documents (id, project_id, document_type, doc_number, title, current_version,
                               created_at, updated_at)
                        VALUES (:id, :p, :t, :n, :title, :v, :at, :at)
                        ON CONFLICT (project_id, document_type) DO NOTHING""")
                .param("id", d.id()).param("p", d.projectId()).param("t", d.documentType()).param("n", d.docNumber())
                .param("title", d.title()).param("v", d.currentVersion()).param("at", ts(d.createdAt())).update();
    }

    public void setCurrentVersion(UUID documentId, int version, Instant at) {
        jdbc.sql("UPDATE generated_documents SET current_version = :v, updated_at = :at WHERE id = :id")
                .param("v", version).param("at", ts(at)).param("id", documentId).update();
    }

    private static DocumentRow document(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new DocumentRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getString("document_type"), rs.getString("doc_number"), rs.getString("title"), rs.getInt("current_version"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    public void insertVersion(VersionRow v) {
        jdbc.sql("""
                        INSERT INTO generated_document_versions (id, document_id, project_id, version_no, status, model, inputs,
                               baseline_no, commit_sha, evidence_ids, adr_ids, missing_evidence, review_reason, approval_id,
                               render_runs, render_detail, content_hash, owner_role, change_note, formats, job_id, generated_by,
                               agent_session_id, created_at, completed_at)
                        VALUES (:id, :d, :p, :v, :s, :model::jsonb, :inputs::jsonb, :b, :c, :e::jsonb, :adr::jsonb, :m, :rr, :a,
                               :runs::jsonb, :detail, :hash, :owner, :note, :formats::jsonb, :job, :by, :session, :at, :done)""")
                .param("id", v.id()).param("d", v.documentId()).param("p", v.projectId()).param("v", v.versionNo())
                .param("s", v.status()).param("model", v.modelJson()).param("inputs", v.inputsJson()).param("b", v.baselineNo())
                .param("c", v.commitSha()).param("e", v.evidenceJson()).param("adr", v.adrJson())
                .param("m", v.missingEvidence()).param("rr", v.reviewReason()).param("a", v.approvalId())
                .param("runs", v.renderRunsJson()).param("detail", v.renderDetail()).param("hash", v.contentHash())
                .param("owner", v.ownerRole()).param("note", v.changeNote()).param("formats", v.formatsJson())
                .param("job", v.jobId()).param("by", v.generatedBy()).param("session", v.agentSessionId())
                .param("at", ts(v.createdAt())).param("done", ts(v.completedAt())).update();
    }

    public Optional<VersionRow> version(UUID id) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM generated_document_versions WHERE id = :id").param("id", id)
                .query(JdbcDocumentStore::version).optional();
    }

    public Optional<VersionRow> versionForUpdate(UUID id) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM generated_document_versions WHERE id = :id FOR UPDATE")
                .param("id", id).query(JdbcDocumentStore::version).optional();
    }

    public Optional<VersionRow> version(UUID documentId, int versionNo) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM generated_document_versions WHERE document_id = :d AND version_no = :v")
                .param("d", documentId).param("v", versionNo).query(JdbcDocumentStore::version).optional();
    }

    public List<VersionRow> versions(UUID documentId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM generated_document_versions WHERE document_id = :d ORDER BY version_no")
                .param("d", documentId).query(JdbcDocumentStore::version).list();
    }

    /** The current version of every document of the project. */
    public List<VersionRow> currentVersions(UUID projectId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                         FROM generated_document_versions
                        WHERE id IN (SELECT v.id FROM generated_document_versions v
                                       JOIN generated_documents d ON d.id = v.document_id AND d.current_version = v.version_no
                                      WHERE v.project_id = :p)""")
                .param("p", projectId).query(JdbcDocumentStore::version).list();
    }

    /** Projects with document versions that can still turn stale. */
    public List<UUID> projectsWithDocuments() {
        return jdbc.sql("""
                        SELECT DISTINCT project_id FROM generated_document_versions
                         WHERE status IN ('INCOMPLETE','COMPLETE','PENDING_APPROVAL','APPROVED','REJECTED')""")
                .query(UUID.class).list();
    }

    public Optional<VersionRow> versionByRenderRun(UUID runId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                         FROM generated_document_versions
                        WHERE render_runs @> jsonb_build_array(jsonb_build_object('runId', CAST(:r AS text)))""")
                .param("r", runId.toString()).query(JdbcDocumentStore::version).optional();
    }

    public Optional<VersionRow> versionByJob(UUID jobId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM generated_document_versions WHERE job_id = :j").param("j", jobId)
                .query(JdbcDocumentStore::version).optional();
    }

    public void setJob(UUID versionId, UUID jobId) {
        jdbc.sql("UPDATE generated_document_versions SET job_id = :j WHERE id = :id").param("j", jobId).param("id", versionId)
                .update();
    }

    public void setRenderRuns(UUID versionId, String runsJson) {
        jdbc.sql("UPDATE generated_document_versions SET render_runs = :r::jsonb WHERE id = :id").param("r", runsJson)
                .param("id", versionId).update();
    }

    /** Stores the assembled model and what it was built from (FR-DGN-007). */
    public void assembled(UUID versionId, String modelJson, String inputsJson, @Nullable Integer baselineNo,
            @Nullable String commitSha, String evidenceJson, String adrJson, int missingEvidence, String contentHash,
            String formatsJson) {
        jdbc.sql("""
                        UPDATE generated_document_versions
                           SET model = :m::jsonb, inputs = :i::jsonb, baseline_no = :b, commit_sha = :c, evidence_ids = :e::jsonb,
                               adr_ids = :a::jsonb, missing_evidence = :n, content_hash = :h, formats = :f::jsonb
                         WHERE id = :id AND status = 'RENDERING'""")
                .param("m", modelJson).param("i", inputsJson).param("b", baselineNo).param("c", commitSha)
                .param("e", evidenceJson).param("a", adrJson).param("n", missingEvidence).param("h", contentHash)
                .param("f", formatsJson).param("id", versionId).update();
    }

    public void appendDetail(UUID versionId, String note) {
        jdbc.sql("""
                        UPDATE generated_document_versions
                           SET render_detail = CASE WHEN render_detail = '' THEN :n ELSE render_detail || '; ' || :n END
                         WHERE id = :id""")
                .param("n", note.length() > 1000 ? note.substring(0, 1000) : note).param("id", versionId).update();
    }

    /** Records the outcome of rendering. */
    public void finishRender(UUID versionId, String status, String detail, Instant at) {
        jdbc.sql("""
                        UPDATE generated_document_versions SET status = :s, render_detail = :d, completed_at = :at
                         WHERE id = :id AND status = 'RENDERING'""")
                .param("s", status).param("d", detail).param("at", ts(at)).param("id", versionId).update();
    }

    public int setStatus(UUID versionId, String from, String to, @Nullable String reason) {
        return jdbc.sql("""
                        UPDATE generated_document_versions SET status = :to, review_reason = COALESCE(:r, review_reason)
                         WHERE id = :id AND status = :from""")
                .param("to", to).param("r", reason).param("id", versionId).param("from", from).update();
    }

    public void setApproval(UUID versionId, UUID approvalId) {
        jdbc.sql("UPDATE generated_document_versions SET approval_id = :a WHERE id = :id").param("a", approvalId)
                .param("id", versionId).update();
    }

    private static VersionRow version(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        Integer baseline = rs.getObject("baseline_no") == null ? null : rs.getInt("baseline_no");
        java.sql.Timestamp done = rs.getTimestamp("completed_at");
        return new VersionRow(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                rs.getObject("project_id", UUID.class), rs.getInt("version_no"), rs.getString("status"),
                rs.getString("model"), rs.getString("inputs"), baseline, rs.getString("commit_sha"),
                rs.getString("evidence_ids"), rs.getString("adr_ids"), rs.getInt("missing_evidence"),
                rs.getString("review_reason"), rs.getObject("approval_id", UUID.class), rs.getString("render_runs"),
                rs.getString("render_detail"), rs.getString("content_hash"), rs.getString("owner_role"),
                rs.getString("change_note"), rs.getString("formats"), rs.getObject("job_id", UUID.class),
                rs.getObject("generated_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(), done == null ? null : done.toInstant());
    }

    // --- files

    public void insertFile(FileRow f) {
        jdbc.sql("""
                        INSERT INTO generated_document_files (id, version_id, format, file_name, content_type, storage_path, sha256,
                               size_bytes, created_at)
                        VALUES (:id, :v, :f, :n, :ct, :p, :sha, :size, :at)""")
                .param("id", f.id()).param("v", f.versionId()).param("f", f.format()).param("n", f.fileName())
                .param("ct", f.contentType()).param("p", f.storagePath()).param("sha", f.sha256()).param("size", f.sizeBytes())
                .param("at", ts(f.createdAt())).update();
    }

    public List<FileRow> files(UUID versionId) {
        return jdbc.sql("SELECT * FROM generated_document_files WHERE version_id = :v ORDER BY format, file_name")
                .param("v", versionId).query((rs, n) -> new FileRow(rs.getObject("id", UUID.class),
                        rs.getObject("version_id", UUID.class), rs.getString("format"), rs.getString("file_name"),
                        rs.getString("content_type"), rs.getString("storage_path"), rs.getString("sha256"),
                        rs.getLong("size_bytes"), rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    // --- narrative

    /** Serialises writes of one section's narrative until the transaction ends. */
    public void lockProse(UUID projectId, String documentType, String sectionKey) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('prose:' || :p || ':' || :t || ':' || :s, 0))")
                .param("p", projectId.toString()).param("t", documentType).param("s", sectionKey).query().singleRow();
    }

    public void insertProse(ProseRow p) {
        jdbc.sql("""
                        INSERT INTO document_section_prose (id, project_id, document_type, section_key, text, sources, written_by,
                               agent_session_id, created_at)
                        VALUES (:id, :p, :t, :s, :text, :src::jsonb, :by, :session, :at)""")
                .param("id", p.id()).param("p", p.projectId()).param("t", p.documentType()).param("s", p.sectionKey())
                .param("text", p.text()).param("src", p.sourcesJson()).param("by", p.writtenBy())
                .param("session", p.agentSessionId()).param("at", ts(p.createdAt())).update();
    }

    /** The latest narrative of each section of a type. */
    public List<ProseRow> latestProse(UUID projectId, String documentType) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (section_key) id, project_id, document_type, section_key, text, sources::text AS sources,
                               written_by, agent_session_id, created_at
                          FROM document_section_prose
                         WHERE project_id = :p AND document_type = :t
                         ORDER BY section_key, created_at DESC""")
                .param("p", projectId).param("t", documentType)
                .query((rs, n) -> new ProseRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        rs.getString("document_type"), rs.getString("section_key"), rs.getString("text"),
                        rs.getString("sources"), rs.getObject("written_by", UUID.class),
                        rs.getObject("agent_session_id", UUID.class), rs.getTimestamp("created_at").toInstant()))
                .list();
    }
}
