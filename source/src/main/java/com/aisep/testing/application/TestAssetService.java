package com.aisep.testing.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.WorkspaceInput;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.infrastructure.JdbcTestStore;
import com.aisep.testing.infrastructure.JdbcTestStore.AssetRow;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The test-assets area (FR-SCM-020, FR-TST-010): test and scan scripts versioned in AI-SEP rather
 * than in the project repository. Every write or delete is a new version; contents are stored
 * write-once and content-addressed. Runs receive a snapshot of the current versions, read-only,
 * under {@code /workspace/tests}.
 */
@Service
public class TestAssetService {

    static final Pattern PATH = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._-]{0,99}(/[A-Za-z0-9_][A-Za-z0-9._-]{0,99}){0,9}");
    static final int MAX_BYTES = 1024 * 1024;
    static final int MAX_FILES = 2000;

    /** One file of a run's asset snapshot. */
    public record ManifestEntry(String path, int version, String contentPath, String sha256, long size) {}

    private final JdbcTestStore store;
    private final ArtifactStore artifacts;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final Clock clock;

    TestAssetService(JdbcTestStore store, ArtifactStore artifacts, AccessDecisions access, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.artifacts = artifacts;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    static String validPath(@Nullable String path) {
        String p = path == null ? "" : path.strip();
        if (p.length() > 200 || !PATH.matcher(p).matches() || p.contains("..")) {
            throw new Errors.BadRequest("INVALID_ASSET_PATH", "Asset paths are relative, use letters, digits, '.', '_', '-' and "
                    + "'/', have no '..' and are at most 200 characters.");
        }
        return p;
    }

    /** Writes a new version of {@code path} (TEST_DESIGN). Returns the version number. */
    @Transactional
    public int write(UUID actorId, UUID projectId, String path, String content, @Nullable String note, @Nullable UUID sessionId) {
        return write(actorId, projectId, path, content, note, sessionId, null);
    }

    /**
     * As above; {@code expectedVersion}, when given, must be the path's latest version (0 for a new
     * path), or the write is refused with 409 (NFR-REL-04).
     */
    @Transactional
    public int write(UUID actorId, UUID projectId, String path, String content, @Nullable String note, @Nullable UUID sessionId,
            @Nullable Integer expectedVersion) {
        access.require(AccessRequest.of(actorId, Operation.TEST_DESIGN, projectId));
        String p = validPath(path);
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new Errors.BadRequest("ASSET_TOO_LARGE", "A test asset is at most 1 MiB.");
        }
        store.lockProject(projectId);
        AssetRow latest = store.latestAsset(projectId, p).orElse(null);
        int current = latest == null || latest.deleted() ? 0 : latest.versionNo();
        if (expectedVersion != null && expectedVersion != current) {
            throw new Errors.Conflict("STALE_VERSION", p + " is at version " + current + "; you edited version " + expectedVersion
                    + ". Reload it and apply your change again.");
        }
        if (latest == null || latest.deleted()) {
            if (store.currentAssets(projectId).size() >= MAX_FILES) {
                throw new Errors.RuleViolation("TOO_MANY_ASSETS", "A project has at most " + MAX_FILES + " test assets.");
            }
        }
        String sha = sha256(bytes);
        if (latest != null && !latest.deleted() && sha.equals(latest.sha256())) {
            return latest.versionNo();
        }
        String contentPath = "test-assets/" + projectId + "/" + sha;
        if (!artifacts.exists(contentPath)) {
            StoredArtifact stored = artifacts.store(contentPath, new ByteArrayInputStream(bytes), MAX_BYTES);
            contentPath = stored.relativePath();
        }
        int version = latest == null ? 1 : latest.versionNo() + 1;
        store.insertAsset(new AssetRow(Ids.newId(), projectId, p, version, contentPath, sha, bytes.length, false,
                note == null ? "" : note.strip(), actorId, sessionId, clock.instant()));
        audit.record(AuditEvent.byUser(actorId, "TEST_ASSET_WRITTEN", projectId, Map.of("path", p, "version", version),
                AuditEvent.Outcome.SUCCESS));
        return version;
    }

    /** Deletes {@code path} by recording a deleted version; history stays. */
    @Transactional
    public void delete(UUID actorId, UUID projectId, String path, @Nullable UUID sessionId) {
        access.require(AccessRequest.of(actorId, Operation.TEST_DESIGN, projectId));
        String p = validPath(path);
        store.lockProject(projectId);
        AssetRow latest = store.latestAsset(projectId, p).filter(a -> !a.deleted())
                .orElseThrow(() -> new Errors.NotFound("The test asset"));
        store.insertAsset(new AssetRow(Ids.newId(), projectId, p, latest.versionNo() + 1, null, null, 0, true, "Deleted",
                actorId, sessionId, clock.instant()));
        audit.record(AuditEvent.byUser(actorId, "TEST_ASSET_DELETED", projectId, Map.of("path", p), AuditEvent.Outcome.SUCCESS));
    }

    @Transactional(readOnly = true)
    public List<AssetRow> current(UUID projectId) {
        return store.currentAssets(projectId);
    }

    @Transactional(readOnly = true)
    public List<AssetRow> history(UUID projectId, String path) {
        return store.assetHistory(projectId, validPath(path));
    }

    /** The content of {@code path} at {@code version}, or the current version when null. */
    @Transactional(readOnly = true)
    public String read(UUID projectId, String path, @Nullable Integer version) {
        return readVersion(projectId, path, version).content();
    }

    /** Content with the version it belongs to, read together so an editor can send the version back. */
    public record VersionedContent(int version, String content) {}

    public VersionedContent readVersion(UUID projectId, String path, @Nullable Integer version) {
        String p = validPath(path);
        AssetRow row = (version == null ? store.latestAsset(projectId, p) : store.asset(projectId, p, version))
                .filter(a -> !a.deleted()).orElseThrow(() -> new Errors.NotFound("The test asset"));
        try (InputStream in = artifacts.open(row.contentPath())) {
            return new VersionedContent(row.versionNo(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read test asset " + p, e);
        }
    }

    /** The current versions, frozen for a run. */
    List<ManifestEntry> snapshot(UUID projectId) {
        return store.currentAssets(projectId).stream()
                .map(a -> new ManifestEntry(a.path(), a.versionNo(), a.contentPath(), a.sha256(), a.sizeBytes())).toList();
    }

    /** A sandbox input over a frozen snapshot. */
    WorkspaceInput input(List<ManifestEntry> manifest) {
        return visitor -> {
            for (ManifestEntry e : manifest) {
                try (InputStream in = artifacts.open(e.contentPath())) {
                    visitor.file(e.path(), e.size(), e.path().endsWith(".sh"), in);
                }
            }
        };
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
