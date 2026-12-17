package com.aisep.scm.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.platform.api.CredentialCipher;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.project.api.RepositoryMode;
import com.aisep.scm.application.SourceControlProvider.BranchInfo;
import com.aisep.scm.application.SourceControlProvider.CommitInfo;
import com.aisep.scm.application.SourceControlProvider.Connection;
import com.aisep.scm.application.SourceControlProvider.ConnectionSettings;
import com.aisep.scm.application.SourceControlProvider.PullRequestInfo;
import com.aisep.scm.application.SourceControlProvider.PullRequestSpec;
import com.aisep.scm.application.SourceControlProvider.PushOutcome;
import com.aisep.scm.application.SourceControlProvider.RemoteRepository;
import com.aisep.scm.domain.BranchRules;
import com.aisep.scm.domain.CommitMessages;
import com.aisep.scm.domain.ScmErrors;
import com.aisep.scm.infrastructure.ArchiveImporter;
import com.aisep.scm.infrastructure.JdbcScmStore;
import com.aisep.scm.infrastructure.JdbcScmStore.OperationRow;
import com.aisep.scm.infrastructure.JdbcScmStore.PullRequestRow;
import com.aisep.scm.infrastructure.JdbcScmStore.RepositoryRow;
import com.aisep.scm.infrastructure.LocalProvider;
import com.aisep.scm.infrastructure.ScmPaths;
import com.aisep.scm.infrastructure.ScmProperties;
import com.aisep.scm.infrastructure.WorkspaceFileSystem;
import com.aisep.shared.Errors;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.URIish;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * The project's repository (SDD 8): connection and repository choice, synchronisation of the
 * working copy, archive import and export, branches, commits, pushes, pull requests and file
 * access. Operations that change the remote re-check access here (in addition to the endpoint or
 * tool guard), consume destructive-operation authorizations where needed, and are recorded with
 * the commit SHA (FR-SCM-010, -011, -013).
 */
@Service
public class RepositoryService implements com.aisep.scm.api.SourceStatus, com.aisep.scm.api.CommitLookup {

    public static final String SYNC_JOB = "scm.sync";

    /** What the UI shows; never contains the credential. */
    public record RepositoryView(UUID projectId, String provider, @Nullable String baseUrl, String authType,
            @Nullable String appId, @Nullable String installationId, @Nullable String credentialHint,
            String connectionStatus, @Nullable String connectionError, @Nullable Instant validatedAt,
            @Nullable String repository, @Nullable String webUrl, @Nullable String defaultBranch, String syncStatus,
            @Nullable String syncError, @Nullable Instant syncedAt, @Nullable String headSha, @Nullable String currentBranch,
            String featureBranchPrefix, boolean configured) {}

    public record BranchView(String name, @Nullable String sha, boolean protectedBranch, boolean feature, boolean remote,
            boolean local, boolean current, boolean defaultBranch) {}

    public record ChangedFile(String path, String change) {}

    public record WorkspaceStatus(@Nullable String branch, @Nullable String headSha, List<ChangedFile> changes) {}

    public record Imported(String branch, String commitSha, int files) {}

    public record PullRequestResult(@Nullable Long number, @Nullable String url, String branch, String headSha,
            String message) {}

    private final JdbcScmStore store;
    private final ProjectDirectory projects;
    private final CredentialCipher cipher;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final JobScheduler jobs;
    private final ScmPaths paths;
    private final ScmProperties properties;
    private final ArchiveImporter importer;
    private final LocalProvider local;
    private final Map<RepositoryMode, SourceControlProvider> providers = new EnumMap<>(RepositoryMode.class);
    private final BranchRules rules;
    private final JsonMapper json;
    private final Clock clock;
    private final Map<UUID, ReentrantLock> locks = new ConcurrentHashMap<>();

    RepositoryService(JdbcScmStore store, ProjectDirectory projects, CredentialCipher cipher, AccessDecisions access,
            AuditRecorder audit, JobScheduler jobs, ScmPaths paths, ScmProperties properties, ArchiveImporter importer,
            LocalProvider local, List<SourceControlProvider> all, JsonMapper json, Clock clock) {
        this.store = store;
        this.projects = projects;
        this.cipher = cipher;
        this.access = access;
        this.audit = audit;
        this.jobs = jobs;
        this.paths = paths;
        this.properties = properties;
        this.importer = importer;
        this.local = local;
        this.json = json;
        this.clock = clock;
        all.forEach(p -> providers.put(p.mode(), p));
        this.rules = new BranchRules(properties.featureBranchPrefix(), properties.protectedBranches());
    }

    public BranchRules rules() {
        return rules;
    }

    // Locking ----------------------------------------------------------------------------------------

    /** Serialises Git work per project: one working copy, one writer at a time. */
    <T> T locked(UUID projectId, Supplier<T> work) {
        ReentrantLock lock = locks.computeIfAbsent(projectId, k -> new ReentrantLock());
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    // Views ------------------------------------------------------------------------------------------

    private ProjectSummary project(UUID projectId) {
        return projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
    }

    public RepositoryView view(UUID projectId) {
        ProjectSummary p = project(projectId);
        RepositoryRow r = store.repository(projectId).filter(row -> row.provider().equals(p.repositoryMode().name()))
                .orElse(null);
        String current = currentBranch(projectId);
        if (r == null) {
            return new RepositoryView(projectId, p.repositoryMode().name(), null,
                    p.repositoryMode() == RepositoryMode.LOCAL ? "NONE" : "", null, null, null,
                    p.repositoryMode() == RepositoryMode.LOCAL ? "VALID" : "UNVERIFIED", null, null,
                    p.repositoryMode() == RepositoryMode.LOCAL ? "Local repository" : null, null,
                    p.repositoryMode() == RepositoryMode.LOCAL ? LocalProvider.DEFAULT_BRANCH : null, "NOT_SYNCED", null, null,
                    null, current, rules.featurePrefix(), false);
        }
        return new RepositoryView(projectId, r.provider(), r.baseUrl(), r.authType(), r.appId(), r.installationId(),
                r.credentialHint(), r.connectionStatus(), r.connectionError(), r.validatedAt(), r.repoName(), r.webUrl(),
                r.defaultBranch(), r.syncStatus(), r.syncError(), r.syncedAt(), r.headSha(), current, rules.featurePrefix(),
                r.repoRef() != null);
    }

    private @Nullable String currentBranch(UUID projectId) {
        Path ws = paths.workspace(projectId);
        if (!Files.isDirectory(ws.resolve(".git"))) {
            return null;
        }
        try (Git git = Git.open(ws.toFile())) {
            return git.getRepository().getBranch();
        } catch (IOException e) {
            return null;
        }
    }

    // Connection (FR-SCM-002, -004, -007, -008) ------------------------------------------------------

    private SourceControlProvider provider(RepositoryMode mode) {
        SourceControlProvider p = providers.get(mode);
        if (p == null) {
            throw new IllegalStateException("No provider for " + mode);
        }
        return p;
    }

    private static String context(UUID projectId) {
        return "scm_repositories:" + projectId;
    }

    private static String hint(String secret) {
        String s = secret.strip();
        if (s.contains("PRIVATE KEY")) {
            return "private key";
        }
        return s.length() <= 8 ? "••••" : "••••" + s.substring(s.length() - 4);
    }

    /**
     * Saves the connection of a GitHub or GitLab project after proving it works, and returns the
     * repositories it can reach. The secret is sealed before it is stored and never returned.
     */
    public List<RemoteRepository> configureConnection(UUID actorId, UUID projectId, @Nullable String baseUrl,
            String authType, @Nullable String appId, @Nullable String installationId, @Nullable String secret) {
        ProjectSummary p = project(projectId);
        if (p.repositoryMode() == RepositoryMode.LOCAL) {
            throw new Errors.RuleViolation("NOT_APPLICABLE", "A local repository needs no connection.");
        }
        SourceControlProvider provider = provider(p.repositoryMode());
        String effectiveSecret = secret;
        RepositoryRow existing = store.repository(projectId).orElse(null);
        if ((secret == null || secret.isBlank()) && existing != null && existing.credentialSealed() != null
                && existing.provider().equals(p.repositoryMode().name()) && existing.authType().equals(authType)) {
            // Keep the stored secret when only other settings change.
            effectiveSecret = cipher.decrypt(existing.credentialSealed(), context(projectId));
        }
        ConnectionSettings settings = new ConnectionSettings(p.repositoryMode(), baseUrl, authType, trim(appId),
                trim(installationId), effectiveSecret == null ? null : effectiveSecret.strip());
        Connection connection = provider.connect(settings);
        Instant now = clock.instant();
        try {
            provider.validateConnection(connection);
        } catch (ScmErrors.InvalidCredential | ScmErrors.ProviderError e) {
            record(actorId, projectId, null, "SCM_CONNECTION_VALIDATE", null, null, AuditEvent.Outcome.FAILURE, e.getMessage());
            throw e;
        }
        List<RemoteRepository> repositories = provider.listRepositories(connection);
        store.saveConnection(projectId, p.repositoryMode().name(), connection.baseUrl(), authType, settings.appId(),
                settings.installationId(), cipher.encrypt(settings.secret(), context(projectId)), hint(settings.secret()),
                "VALID", null, now, actorId, now);
        deleteWorkspace(projectId);
        record(actorId, projectId, null, "SCM_CONNECTION_SAVE", null, null, AuditEvent.Outcome.SUCCESS,
                "provider=" + p.repositoryMode() + " auth=" + authType + " repositories=" + repositories.size());
        return repositories;
    }

    private static @Nullable String trim(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private RepositoryRow requireRow(UUID projectId) {
        ProjectSummary p = project(projectId);
        return store.repository(projectId).filter(r -> r.provider().equals(p.repositoryMode().name()))
                .orElseThrow(() -> new ScmErrors.NotReady("NOT_CONFIGURED",
                        p.repositoryMode() == RepositoryMode.LOCAL ? "The local repository has not been created yet."
                                : "Connect the project to " + p.repositoryMode().name().charAt(0)
                                        + p.repositoryMode().name().substring(1).toLowerCase(java.util.Locale.ROOT) + " first."));
    }

    private Connection connection(RepositoryRow row) {
        RepositoryMode mode = RepositoryMode.valueOf(row.provider());
        String secret = row.credentialSealed() == null ? null : cipher.decrypt(row.credentialSealed(), context(row.projectId()));
        return provider(mode).connect(new ConnectionSettings(mode, row.baseUrl(), row.authType(), row.appId(),
                row.installationId(), secret));
    }

    private RemoteRepository remote(RepositoryRow row) {
        if ("LOCAL".equals(row.provider())) {
            return local.repositoryFor(row.projectId(), row.defaultBranch());
        }
        if (row.repoRef() == null || row.cloneUrl() == null || row.defaultBranch() == null) {
            throw new ScmErrors.NotReady("NO_REPOSITORY", "Choose the repository for this project first.");
        }
        return new RemoteRepository(row.repoRef(), row.repoName() == null ? row.repoRef() : row.repoName(), row.cloneUrl(),
                row.webUrl(), row.defaultBranch());
    }

    /** Checks the stored credential again and lists the repositories it reaches. */
    public List<RemoteRepository> revalidate(UUID actorId, UUID projectId) {
        RepositoryRow row = requireRow(projectId);
        Connection c = connection(row);
        SourceControlProvider provider = provider(RepositoryMode.valueOf(row.provider()));
        try {
            provider.validateConnection(c);
            List<RemoteRepository> repos = provider.listRepositories(c);
            store.setConnectionStatus(projectId, "VALID", null, clock.instant());
            return repos;
        } catch (ScmErrors.InvalidCredential | ScmErrors.ProviderError e) {
            store.setConnectionStatus(projectId, "INVALID", e.getMessage(), clock.instant());
            record(actorId, projectId, null, "SCM_CONNECTION_VALIDATE", null, null, AuditEvent.Outcome.FAILURE, e.getMessage());
            throw e;
        }
    }

    /** Links the project to one repository the credential can reach (FR-SCM-007) and starts the first sync. */
    public RepositoryView linkRepository(UUID actorId, UUID projectId, String ref) {
        RepositoryRow row = requireRow(projectId);
        if ("LOCAL".equals(row.provider())) {
            throw new Errors.RuleViolation("NOT_APPLICABLE", "A local project always uses its own repository.");
        }
        Connection c = connection(row);
        RemoteRepository repo = provider(RepositoryMode.valueOf(row.provider())).repository(c, ref.strip());
        locked(projectId, () -> {
            deleteWorkspace(projectId);
            store.linkRepository(projectId, repo.ref(), repo.name(), repo.cloneUrl(), repo.webUrl(), repo.defaultBranch(),
                    clock.instant());
            return null;
        });
        record(actorId, projectId, null, "SCM_REPOSITORY_LINK", repo.defaultBranch(), null, AuditEvent.Outcome.SUCCESS,
                "repository=" + repo.ref());
        requestSync(actorId, projectId);
        return view(projectId);
    }

    // Local repository -------------------------------------------------------------------------------

    /** Creates the row, the bare repository and the working copy of a local project if missing. */
    private RepositoryRow ensureLocal(UUID actorId, UUID projectId) {
        ProjectSummary p = project(projectId);
        if (p.repositoryMode() != RepositoryMode.LOCAL) {
            throw new Errors.RuleViolation("NOT_LOCAL", "This project uses " + p.repositoryMode() + ", not a local repository.");
        }
        RepositoryRow row = store.repository(projectId).filter(r -> r.provider().equals("LOCAL")).orElse(null);
        if (row == null) {
            Instant now = clock.instant();
            store.saveConnection(projectId, "LOCAL", null, "NONE", null, null, null, null, "VALID", null, now, actorId, now);
            store.linkRepository(projectId, projectId.toString(), "Local repository",
                    paths.bareRepository(projectId).toUri().toString(), null, LocalProvider.DEFAULT_BRANCH, now);
            local.repositoryFor(projectId, LocalProvider.DEFAULT_BRANCH);
            row = store.repository(projectId).orElseThrow();
        }
        return row;
    }

    // Synchronisation ----------------------------------------------------------------------------------

    /** Starts a sync job; local projects are created and synced at once. */
    public void requestSync(UUID actorId, UUID projectId) {
        ProjectSummary p = project(projectId);
        if (p.repositoryMode() == RepositoryMode.LOCAL) {
            ensureLocal(actorId, projectId);
            sync(projectId);
            return;
        }
        RepositoryRow row = requireRow(projectId);
        remote(row);
        store.setSync(projectId, "SYNCING", null, null, clock.instant());
        jobs.submit(JobRequest.of(SYNC_JOB, ConcurrencyClass.GIT, json.writeValueAsString(Map.of("projectId", projectId.toString())))
                .forProject(projectId).requestedBy(actorId).withMaxAttempts(2));
    }

    /**
     * Clones the working copy if missing, otherwise fetches and fast-forwards the checked-out branch
     * when it has no local changes. Never discards uncommitted work.
     */
    public void sync(UUID projectId) {
        locked(projectId, () -> {
            RepositoryRow row = requireRow(projectId);
            SourceControlProvider provider = provider(RepositoryMode.valueOf(row.provider()));
            Connection c = connection(row);
            RemoteRepository repo = remote(row);
            Path ws = paths.workspace(projectId);
            try {
                if (!Files.isDirectory(ws.resolve(".git"))) {
                    deleteWorkspace(projectId);
                    Files.createDirectories(ws.getParent());
                    provider.cloneRepository(c, repo, ws);
                } else {
                    provider.fetch(c, repo, ws);
                    fastForward(ws);
                }
                store.setSync(projectId, "READY", null, head(ws), clock.instant());
            } catch (RuntimeException | IOException e) {
                String message = e instanceof com.aisep.shared.AisepException ? e.getMessage() : "The working copy could not be synchronised.";
                store.setSync(projectId, "FAILED", message, null, clock.instant());
                if (e instanceof RuntimeException re) {
                    throw re;
                }
                throw new ScmErrors.ProviderError(message);
            }
            return null;
        });
    }

    private static void fastForward(Path ws) {
        try (Git git = Git.open(ws.toFile())) {
            Repository repo = git.getRepository();
            String branch = repo.getBranch();
            Ref upstream = repo.findRef(Constants.R_REMOTES + "origin/" + branch);
            if (upstream == null || !git.status().call().isClean()) {
                return;
            }
            MergeResult r = git.merge().include(upstream).setFastForward(org.eclipse.jgit.api.MergeCommand.FastForwardMode.FF_ONLY)
                    .setCommit(true).call();
            if (!r.getMergeStatus().isSuccessful()) {
                // Diverged: leave the local branch as it is; pushing will report the conflict.
                return;
            }
        } catch (IOException | GitAPIException e) {
            throw new ScmErrors.ProviderError("The working copy could not be updated: " + e.getMessage());
        }
    }

    private static @Nullable String head(Path ws) {
        try (Git git = Git.open(ws.toFile())) {
            ObjectId id = git.getRepository().resolve(Constants.HEAD);
            return id == null ? null : id.name();
        } catch (IOException e) {
            return null;
        }
    }

    private void deleteWorkspace(UUID projectId) {
        ScmPaths.deleteTree(paths.workspace(projectId));
    }

    /** The working copy, synchronising a local project on first use. */
    Path readyWorkspace(UUID actorId, UUID projectId) {
        Path ws = paths.workspace(projectId);
        if (Files.isDirectory(ws.resolve(".git"))) {
            return ws;
        }
        if (project(projectId).repositoryMode() == RepositoryMode.LOCAL) {
            ensureLocal(actorId, projectId);
            sync(projectId);
            return ws;
        }
        RepositoryRow row = requireRow(projectId);
        throw new ScmErrors.NotReady("WORKSPACE_NOT_READY", "SYNCING".equals(row.syncStatus())
                ? "The repository is being synchronised; try again shortly."
                : "The working copy is not ready; synchronise the repository first.");
    }

    public WorkspaceFileSystem files(UUID actorId, UUID projectId) {
        return new WorkspaceFileSystem(readyWorkspace(actorId, projectId), properties.readMaxSize().toBytes(),
                properties.writeMaxSize().toBytes());
    }

    /** Writing is refused unless the user may write code now (FR-SCM-015), whatever path led here. */
    public WorkspaceFileSystem writableFiles(UUID actorId, UUID projectId) {
        access.require(AccessRequest.of(actorId, Operation.CODE_WRITE, projectId));
        return files(actorId, projectId);
    }

    /** The working copy if it exists, without creating anything. */
    public Optional<Path> existingWorkspace(UUID projectId) {
        Path ws = paths.workspace(projectId);
        return Files.isDirectory(ws.resolve(".git")) ? Optional.of(ws) : Optional.empty();
    }

    // Import (FR-SCM-005, -006) ------------------------------------------------------------------------

    public enum ImportKind { ZIP, ARCHIVE }

    /**
     * Imports into a local project. A source ZIP becomes one commit on the default branch; a
     * repository archive (Git bundle, or a ZIP of a repository) brings its branches and history.
     */
    public Imported importArchive(UUID actorId, UUID projectId, ImportKind kind, Path upload, String fileName) {
        RepositoryRow row = ensureLocal(actorId, projectId);
        return locked(projectId, () -> {
            Imported result;
            try {
                result = kind == ImportKind.ZIP ? importZip(actorId, projectId, row, upload, fileName)
                        : importRepository(projectId, upload, fileName);
            } catch (RuntimeException e) {
                record(actorId, projectId, null, "SCM_IMPORT", null, null, AuditEvent.Outcome.FAILURE,
                        kind + " " + fileName + ": " + e.getMessage());
                throw e;
            }
            record(actorId, projectId, null, "SCM_IMPORT", result.branch(), result.commitSha(), AuditEvent.Outcome.SUCCESS,
                    kind + " " + fileName + " files=" + result.files());
            return result;
        });
    }

    private Imported importZip(UUID actorId, UUID projectId, RepositoryRow row, Path upload, String fileName) {
        String branch = row.defaultBranch() == null ? LocalProvider.DEFAULT_BRANCH : row.defaultBranch();
        try (Repository bare = local.openBare(projectId); ObjectInserter inserter = bare.newObjectInserter()) {
            ArchiveImporter.ImportedTree tree = importer.zipToTree(upload, bare);
            ObjectId parent = bare.resolve(Constants.R_HEADS + branch);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(tree.treeId());
            if (parent != null) {
                cb.setParentId(parent);
            }
            PersonIdent ident = identity();
            cb.setAuthor(ident);
            cb.setCommitter(ident);
            String safeName = fileName.replaceAll("[\\r\\n]", " ");
            cb.setMessage(CommitMessages.withTrailers("Import " + safeName, actorId, projectId, null));
            ObjectId commit = inserter.insert(cb);
            inserter.flush();
            RefUpdate update = bare.updateRef(Constants.R_HEADS + branch);
            update.setNewObjectId(commit);
            update.setExpectedOldObjectId(parent == null ? ObjectId.zeroId() : parent);
            update.setRefLogMessage("import " + safeName, false);
            RefUpdate.Result r = update.update();
            if (r != RefUpdate.Result.NEW && r != RefUpdate.Result.FAST_FORWARD) {
                throw new Errors.Conflict("IMPORT_CONFLICT", "The branch changed during the import; try again.");
            }
            afterImport(projectId);
            return new Imported(branch, commit.name(), tree.files());
        } catch (IOException e) {
            throw new ScmErrors.NotReady("REPOSITORY_UNAVAILABLE", "The local repository could not be written.");
        }
    }

    private Imported importRepository(UUID projectId, Path upload, String fileName) {
        Path scratch = paths.newScratch();
        try {
            URIish source;
            if (isBundle(upload)) {
                Path bundle = scratch.resolve("import.bundle");
                Files.copy(upload, bundle);
                source = new URIish(bundle.toUri().toURL());
            } else {
                Path repoDir = importer.extractRepository(upload, scratch.resolve("repo"));
                source = new URIish(repoDir.toUri().toURL());
            }
            String defaultBranch;
            try (Repository bare = local.openBare(projectId); Git git = new Git(bare)) {
                git.fetch().setRemote(source.toString())
                        .setRefSpecs(new RefSpec("+refs/heads/*:refs/heads/*"), new RefSpec("+refs/tags/*:refs/tags/*"))
                        .setTimeout(timeout()).call();
                List<Ref> heads = bare.getRefDatabase().getRefsByPrefix(Constants.R_HEADS);
                if (heads.isEmpty()) {
                    throw new ScmErrors.UnsafeContent("EMPTY_ARCHIVE", "The repository archive has no branches.");
                }
                defaultBranch = heads.stream().map(h -> h.getName().substring(Constants.R_HEADS.length()))
                        .filter(n -> n.equals("main") || n.equals("master")).findFirst()
                        .orElse(heads.getFirst().getName().substring(Constants.R_HEADS.length()));
                RefUpdate head = bare.updateRef(Constants.HEAD);
                head.link(Constants.R_HEADS + defaultBranch);
                ObjectId tip = bare.resolve(Constants.R_HEADS + defaultBranch);
                store.setDefaultBranch(projectId, defaultBranch, clock.instant());
                deleteWorkspace(projectId);
                afterImport(projectId);
                return new Imported(defaultBranch, tip == null ? "" : tip.name(), heads.size());
            }
        } catch (GitAPIException e) {
            throw new ScmErrors.UnsafeContent("INVALID_ARCHIVE", "The repository archive could not be read: "
                    + e.getMessage().replaceAll("file:[^\\s]*", "the archive"));
        } catch (IOException e) {
            throw new ScmErrors.UnsafeContent("INVALID_ARCHIVE", "The repository archive could not be read.");
        } finally {
            ScmPaths.deleteTree(scratch);
        }
    }

    private static boolean isBundle(Path file) {
        try (var in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(16);
            String s = new String(head, java.nio.charset.StandardCharsets.US_ASCII);
            return s.startsWith("# v2 git bundle") || s.startsWith("# v3 git bundle");
        } catch (IOException e) {
            return false;
        }
    }

    private void afterImport(UUID projectId) {
        // The working copy follows the repository; unsynced local changes would be lost, so a working
        // copy with changes is kept and only fetched.
        Path ws = paths.workspace(projectId);
        RepositoryRow row = store.repository(projectId).orElseThrow();
        try {
            if (Files.isDirectory(ws.resolve(".git"))) {
                local.fetch(localConnection(), remote(row), ws);
                fastForward(ws);
            } else {
                Files.createDirectories(ws.getParent());
                local.cloneRepository(localConnection(), remote(row), ws);
            }
            store.setSync(projectId, "READY", null, head(ws), clock.instant());
        } catch (IOException e) {
            store.setSync(projectId, "FAILED", "The working copy could not be prepared.", null, clock.instant());
        }
    }

    private Connection localConnection() {
        return local.connect(new ConnectionSettings(RepositoryMode.LOCAL, null, "NONE", null, null, null));
    }

    private int timeout() {
        return (int) Math.max(5, properties.gitTimeout().toSeconds());
    }

    private PersonIdent identity() {
        return new PersonIdent(properties.botName(), properties.botEmail(), clock.instant(), ZoneOffset.UTC);
    }

    // Branches and history -----------------------------------------------------------------------------

    public List<BranchView> branches(UUID projectId) {
        RepositoryRow row = requireRow(projectId);
        RemoteRepository repo = remote(row);
        SourceControlProvider provider = provider(RepositoryMode.valueOf(row.provider()));
        Map<String, BranchView> out = new LinkedHashMap<>();
        for (BranchInfo b : provider.listBranches(connection(row), repo)) {
            out.put(b.name(), new BranchView(b.name(), b.sha(), b.protectedBranch() || rules.isProtected(b.name(), repo.defaultBranch()),
                    rules.isFeatureBranch(b.name()), true, false, false, b.name().equals(repo.defaultBranch())));
        }
        Path ws = paths.workspace(projectId);
        if (Files.isDirectory(ws.resolve(".git"))) {
            try (Git git = Git.open(ws.toFile())) {
                Repository r = git.getRepository();
                String current = r.getBranch();
                for (Ref ref : r.getRefDatabase().getRefsByPrefix(Constants.R_HEADS)) {
                    String name = ref.getName().substring(Constants.R_HEADS.length());
                    BranchView remoteView = out.get(name);
                    String sha = ref.getObjectId() == null ? null : ref.getObjectId().name();
                    out.put(name, new BranchView(name, sha, remoteView != null ? remoteView.protectedBranch()
                            : rules.isProtected(name, repo.defaultBranch()), rules.isFeatureBranch(name), remoteView != null,
                            true, name.equals(current), name.equals(repo.defaultBranch())));
                }
                if (!out.containsKey(current) && r.resolve(Constants.HEAD) == null) {
                    out.put(current, new BranchView(current, null, rules.isProtected(current, repo.defaultBranch()),
                            rules.isFeatureBranch(current), false, true, true, current.equals(repo.defaultBranch())));
                }
            } catch (IOException e) {
                // The working copy is optional for this view.
            }
        }
        return new ArrayList<>(out.values());
    }

    public List<CommitInfo> commits(UUID actorId, UUID projectId, @Nullable String ref, int limit) {
        RepositoryRow row = requireRow(projectId);
        Path ws = readyWorkspace(actorId, projectId);
        String r = ref == null || ref.isBlank() ? currentOrDefault(ws, row) : BranchRules.requireValid(ref);
        return provider(RepositoryMode.valueOf(row.provider())).getCommitHistory(ws, r, limit);
    }

    /**
     * Commit history of the working copy's current branch, newest first, read by the platform itself
     * (generated documents and trace links; the caller has authorized the reader). Empty without a
     * working copy.
     */
    public List<CommitInfo> history(UUID projectId, int limit) {
        RepositoryRow row = store.repository(projectId).orElse(null);
        Optional<Path> ws = existingWorkspace(projectId);
        if (row == null || ws.isEmpty()) {
            return List.of();
        }
        try (Git git = Git.open(ws.get().toFile())) {
            if (git.getRepository().resolve(Constants.HEAD) == null) {
                return List.of();
            }
        } catch (IOException e) {
            return List.of();
        }
        return provider(RepositoryMode.valueOf(row.provider())).getCommitHistory(ws.get(), currentOrDefault(ws.get(), row), limit);
    }

    private String currentOrDefault(Path ws, RepositoryRow row) {
        try (Git git = Git.open(ws.toFile())) {
            if (git.getRepository().resolve(Constants.HEAD) != null) {
                return git.getRepository().getBranch();
            }
        } catch (IOException e) {
            // fall through
        }
        return remote(row).defaultBranch();
    }

    public WorkspaceStatus status(UUID actorId, UUID projectId) {
        Path ws = readyWorkspace(actorId, projectId);
        try (Git git = Git.open(ws.toFile())) {
            Status s = git.status().call();
            List<ChangedFile> changes = new ArrayList<>();
            s.getAdded().forEach(f -> changes.add(new ChangedFile(f, "ADDED")));
            s.getChanged().forEach(f -> changes.add(new ChangedFile(f, "CHANGED")));
            s.getModified().forEach(f -> changes.add(new ChangedFile(f, "MODIFIED")));
            s.getUntracked().forEach(f -> changes.add(new ChangedFile(f, "UNTRACKED")));
            s.getMissing().forEach(f -> changes.add(new ChangedFile(f, "DELETED")));
            s.getRemoved().forEach(f -> changes.add(new ChangedFile(f, "DELETED")));
            changes.sort((a, b) -> a.path().compareTo(b.path()));
            return new WorkspaceStatus(git.getRepository().getBranch(), head(ws), changes);
        } catch (IOException | GitAPIException e) {
            throw new ScmErrors.NotReady("WORKSPACE_MISSING", "The working copy could not be read.");
        }
    }

    /** Creates a feature branch in the working copy (FR-SCM-010) and checks it out. */
    public String createBranch(UUID actorId, UUID projectId, @Nullable UUID jobId, String name, @Nullable String from) {
        String branch = BranchRules.requireValid(name);
        if (!rules.isFeatureBranch(branch)) {
            throw new Errors.RuleViolation("NOT_A_FEATURE_BRANCH",
                    "Work happens on feature branches whose names start with " + rules.featurePrefix() + ".");
        }
        RepositoryRow row = requireRow(projectId);
        Path ws = readyWorkspace(actorId, projectId);
        return locked(projectId, () -> {
            provider(RepositoryMode.valueOf(row.provider())).createBranch(ws, branch, from == null || from.isBlank() ? null
                    : BranchRules.requireValid(from));
            record(actorId, projectId, jobId, "SCM_BRANCH_CREATE", branch, head(ws), AuditEvent.Outcome.SUCCESS, "");
            return branch;
        });
    }

    // Commit and push (FR-SCM-010, -011, -014) ----------------------------------------------------------

    /**
     * Commits every change in the working copy on a feature branch with the bot identity and the
     * AI-SEP trailers. {@code branch} is created from the current commit when it does not exist.
     */
    public CommitInfo commit(UUID actorId, UUID projectId, @Nullable UUID jobId, String message, @Nullable String branch) {
        access.require(AccessRequest.of(actorId, Operation.GIT_COMMIT, projectId));
        RepositoryRow row = requireRow(projectId);
        Path ws = readyWorkspace(actorId, projectId);
        String fullMessage = CommitMessages.withTrailers(message, actorId, projectId, jobId);
        return locked(projectId, () -> {
            SourceControlProvider provider = provider(RepositoryMode.valueOf(row.provider()));
            String target = branch == null || branch.isBlank() ? currentBranch(projectId) : BranchRules.requireValid(branch);
            if (target == null || !rules.isFeatureBranch(target)) {
                throw new Errors.RuleViolation("NOT_A_FEATURE_BRANCH",
                        "Commit on a feature branch whose name starts with " + rules.featurePrefix() + ".");
            }
            provider.createBranch(ws, target, null);
            CommitInfo c;
            try {
                c = provider.commitChanges(ws, fullMessage, identity());
            } catch (RuntimeException e) {
                record(actorId, projectId, jobId, "SCM_COMMIT", target, null, AuditEvent.Outcome.FAILURE, e.getMessage());
                throw e;
            }
            record(actorId, projectId, jobId, "SCM_COMMIT", target, c.sha(), AuditEvent.Outcome.SUCCESS, c.subject());
            return c;
        });
    }

    /** The operations a push needs: protected or non-feature target and force each need their own authorization. */
    List<Operation> pushOperations(String branch, boolean force, boolean providerProtected, String defaultBranch) {
        List<Operation> ops = new ArrayList<>();
        boolean feature = rules.isFeatureBranch(branch) && !providerProtected && !rules.isProtected(branch, defaultBranch);
        ops.add(feature ? Operation.GIT_PUSH_FEATURE : Operation.GIT_PUSH_PROTECTED);
        if (force) {
            ops.add(Operation.GIT_FORCE_PUSH);
        }
        return ops;
    }

    /**
     * Pushes a branch. Feature branches need GIT_PUSH_FEATURE; protected, default or other branches
     * need a GIT_PUSH_PROTECTED authorization and force pushes a GIT_FORCE_PUSH authorization, each
     * for that branch and used up by the push (BR-20).
     */
    public PushOutcome push(UUID actorId, UUID projectId, @Nullable UUID jobId, String branchName, boolean force) {
        String branch = BranchRules.requireValid(branchName);
        RepositoryRow row = requireRow(projectId);
        RemoteRepository repo = remote(row);
        SourceControlProvider provider = provider(RepositoryMode.valueOf(row.provider()));
        Connection c = connection(row);
        Path ws = readyWorkspace(actorId, projectId);
        boolean providerProtected = provider.listBranches(c, repo).stream()
                .anyMatch(b -> b.name().equals(branch) && b.protectedBranch());
        List<Operation> ops = pushOperations(branch, force, providerProtected, repo.defaultBranch());
        for (Operation op : ops) {
            AccessRequest request = AccessRequest.of(actorId, op, projectId).withTarget(branch);
            if (access.decide(request) instanceof AccessDecision.Deny deny) {
                record(actorId, projectId, jobId, "SCM_PUSH", branch, null, AuditEvent.Outcome.DENIED, op + ": " + deny.reason());
                if (deny.reason() == AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING) {
                    throw new ScmErrors.AuthorizationRequired(op.name(), branch);
                }
                throw new AccessDenied(deny.reason());
            }
        }
        return locked(projectId, () -> {
            for (Operation op : ops) {
                if (op.spec().destructive()
                        && !access.consumeDestructiveAuthorization(AccessRequest.of(actorId, op, projectId).withTarget(branch))) {
                    throw new ScmErrors.AuthorizationRequired(op.name(), branch);
                }
            }
            PushOutcome outcome;
            try {
                outcome = provider.pushChanges(c, repo, ws, branch, force);
            } catch (RuntimeException e) {
                record(actorId, projectId, jobId, "SCM_PUSH", branch, null, AuditEvent.Outcome.FAILURE, e.getMessage());
                throw e;
            }
            record(actorId, projectId, jobId, force ? "SCM_FORCE_PUSH" : "SCM_PUSH", branch, outcome.sha(),
                    outcome.ok() ? AuditEvent.Outcome.SUCCESS : AuditEvent.Outcome.FAILURE,
                    outcome.status() + (outcome.rejected() == null ? "" : ": " + outcome.rejected()));
            if (!outcome.ok()) {
                throw new Errors.Conflict("PUSH_REJECTED", "The push was rejected (" + outcome.status() + ")"
                        + (outcome.rejected() == null ? "." : ": " + outcome.rejected())
                        + ("REJECTED_NONFASTFORWARD".equals(outcome.status()) ? " A force push needs an authorization." : ""));
            }
            return outcome;
        });
    }

    /** Deletes a branch on the remote; always needs a GIT_BRANCH_DELETE authorization (FR-SCM-011). */
    public void deleteBranch(UUID actorId, UUID projectId, String branchName) {
        String branch = BranchRules.requireValid(branchName);
        RepositoryRow row = requireRow(projectId);
        RemoteRepository repo = remote(row);
        if (branch.equals(repo.defaultBranch())) {
            throw new Errors.RuleViolation("DEFAULT_BRANCH", "The default branch cannot be deleted.");
        }
        AccessRequest request = AccessRequest.of(actorId, Operation.GIT_BRANCH_DELETE, projectId).withTarget(branch);
        if (access.decide(request) instanceof AccessDecision.Deny deny) {
            record(actorId, projectId, null, "SCM_BRANCH_DELETE", branch, null, AuditEvent.Outcome.DENIED, deny.reason().name());
            if (deny.reason() == AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING) {
                throw new ScmErrors.AuthorizationRequired(Operation.GIT_BRANCH_DELETE.name(), branch);
            }
            throw new AccessDenied(deny.reason());
        }
        Path ws = readyWorkspace(actorId, projectId);
        locked(projectId, () -> {
            if (branch.equals(currentBranch(projectId))) {
                throw new Errors.RuleViolation("BRANCH_CHECKED_OUT", "Switch the working copy to another branch first.");
            }
            if (!access.consumeDestructiveAuthorization(request)) {
                throw new ScmErrors.AuthorizationRequired(Operation.GIT_BRANCH_DELETE.name(), branch);
            }
            try {
                provider(RepositoryMode.valueOf(row.provider())).deleteBranch(connection(row), repo, ws, branch);
            } catch (RuntimeException e) {
                record(actorId, projectId, null, "SCM_BRANCH_DELETE", branch, null, AuditEvent.Outcome.FAILURE, e.getMessage());
                throw e;
            }
            record(actorId, projectId, null, "SCM_BRANCH_DELETE", branch, null, AuditEvent.Outcome.SUCCESS, "");
            return null;
        });
    }

    // Pull requests (FR-SCM-012) -------------------------------------------------------------------------

    /**
     * Pushes a feature branch and opens a pull/merge request whose description links the
     * requirements, the task and the evidence. Local projects get the push only.
     */
    public PullRequestResult openPullRequest(UUID actorId, UUID projectId, @Nullable UUID jobId, @Nullable UUID sessionId,
            String title, @Nullable String summary, String branchName, List<String> requirementKeys, @Nullable String task,
            List<String> evidence) {
        String branch = BranchRules.requireValid(branchName);
        if (!rules.isFeatureBranch(branch)) {
            throw new Errors.RuleViolation("NOT_A_FEATURE_BRANCH", "Pull requests come from feature branches (" + rules.featurePrefix() + "…).");
        }
        String cleanTitle = title == null ? "" : title.strip().replaceAll("[\\r\\n]+", " ");
        if (cleanTitle.isEmpty() || cleanTitle.length() > 250) {
            throw new Errors.BadRequest("TITLE_REQUIRED", "Give a title of up to 250 characters.");
        }
        Set<String> keys = new LinkedHashSet<>();
        for (String k : requirementKeys) {
            if (!k.matches("[A-Z]{1,6}-\\d{1,6}")) {
                throw new Errors.BadRequest("INVALID_REQUIREMENT_KEY", "\"" + k + "\" is not a requirement key such as FR-001.");
            }
            keys.add(k);
        }
        PushOutcome pushed = push(actorId, projectId, jobId, branch, false);
        RepositoryRow row = requireRow(projectId);
        RemoteRepository repo = remote(row);
        ProjectSummary p = project(projectId);
        List<CommitInfo> commits = provider(RepositoryMode.valueOf(row.provider()))
                .getCommitHistory(paths.workspace(projectId), branch, 20);
        String body = pullRequestBody(summary, keys, task, evidence, commits, p, jobId, sessionId);
        if ("LOCAL".equals(row.provider())) {
            return new PullRequestResult(null, null, branch, pushed.sha(),
                    "The branch " + branch + " is in the local repository at " + pushed.sha().substring(0, 12)
                            + "; local repositories have no pull requests.");
        }
        PullRequestInfo pr;
        try {
            pr = provider(RepositoryMode.valueOf(row.provider())).createPullRequest(connection(row), repo,
                    new PullRequestSpec(cleanTitle, body, branch, repo.defaultBranch()));
        } catch (RuntimeException e) {
            record(actorId, projectId, jobId, "SCM_PULL_REQUEST", branch, pushed.sha(), AuditEvent.Outcome.FAILURE, e.getMessage());
            throw e;
        }
        store.insertPullRequest(new PullRequestRow(UUID.randomUUID(), projectId, row.provider(), pr.number(), pr.url(),
                cleanTitle, branch, repo.defaultBranch(), pushed.sha(), actorId, sessionId, clock.instant()));
        record(actorId, projectId, jobId, "SCM_PULL_REQUEST", branch, pushed.sha(), AuditEvent.Outcome.SUCCESS,
                "#" + pr.number() + " " + pr.url());
        return new PullRequestResult(pr.number(), pr.url(), branch, pushed.sha(),
                "Opened #" + pr.number() + " (" + pr.url() + ") from " + branch + " into " + repo.defaultBranch() + ".");
    }

    static String pullRequestBody(@Nullable String summary, Set<String> requirementKeys, @Nullable String task,
            List<String> evidence, List<CommitInfo> commits, ProjectSummary project, @Nullable UUID jobId,
            @Nullable UUID sessionId) {
        StringBuilder sb = new StringBuilder();
        if (summary != null && !summary.isBlank()) {
            sb.append(summary.strip()).append("\n\n");
        }
        sb.append("## Traceability\n\n");
        sb.append("- **Project:** ").append(project.key()).append(" — ").append(project.name()).append('\n');
        sb.append("- **Requirements:** ").append(requirementKeys.isEmpty() ? "none given" : String.join(", ", requirementKeys))
                .append('\n');
        sb.append("- **Task:** ").append(task == null || task.isBlank() ? (sessionId == null ? "not given" : "agent session " + sessionId)
                : task.strip().replaceAll("[\\r\\n]+", " ")).append('\n');
        if (jobId != null) {
            sb.append("- **Job:** ").append(jobId).append('\n');
        }
        sb.append("\n## Evidence\n\n");
        for (String e : evidence) {
            if (!e.isBlank()) {
                sb.append("- ").append(e.strip().replaceAll("[\\r\\n]+", " ")).append('\n');
            }
        }
        for (CommitInfo c : commits.subList(0, Math.min(commits.size(), 10))) {
            sb.append("- Commit ").append(c.sha(), 0, 12).append(": ").append(c.subject()).append('\n');
        }
        sb.append("\n_Opened by AI-SEP. Commits carry AI-SEP-User, AI-SEP-Project and AI-SEP-Job trailers._\n");
        return sb.toString();
    }

    public List<PullRequestRow> pullRequests(UUID projectId) {
        return store.pullRequests(projectId);
    }

    public List<OperationRow> operations(UUID projectId) {
        return store.operations(projectId, 100);
    }

    // Audit (FR-SCM-013) ----------------------------------------------------------------------------------

    void record(UUID actorId, UUID projectId, @Nullable UUID jobId, String operation, @Nullable String branch,
            @Nullable String sha, AuditEvent.Outcome outcome, @Nullable String detail) {
        RepositoryRow row = store.repository(projectId).orElse(null);
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("repository", row == null || row.repoRef() == null ? "" : row.provider() + ":" + row.repoRef());
        target.put("operation", operation);
        target.put("result", outcome.name());
        if (branch != null) {
            target.put("branch", branch);
        }
        if (sha != null) {
            target.put("commitSha", sha);
        }
        if (jobId != null) {
            target.put("jobId", jobId.toString());
        }
        String cleanDetail = detail == null ? "" : detail.length() > 1000 ? detail.substring(0, 1000) : detail;
        if (!cleanDetail.isEmpty()) {
            target.put("detail", cleanDetail);
        }
        AuditEvent event = new AuditEvent(actorId, jobId == null ? AuditEvent.ActorType.USER : AuditEvent.ActorType.AGENT,
                operation, projectId, target, outcome);
        audit.recordIndependently(event);
        store.insertOperation(new OperationRow(UUID.randomUUID(), projectId, actorId, jobId, operation, branch, sha,
                outcome.name(), cleanDetail, clock.instant()));
    }

    // Archive export -------------------------------------------------------------------------------------

    /** The tree of {@code ref} (default branch when empty) as a ZIP; links are stored as links. */
    public void exportArchive(UUID actorId, UUID projectId, @Nullable String ref, java.io.OutputStream out) {
        RepositoryRow row = requireRow(projectId);
        Path ws = readyWorkspace(actorId, projectId);
        String r = ref == null || ref.isBlank() ? remote(row).defaultBranch() : BranchRules.requireValid(ref);
        GitTrees.zip(ws, r, out);
    }

    public GitTrees.TreeListing listAt(UUID actorId, UUID projectId, String ref, String path) {
        Path ws = readyWorkspace(actorId, projectId);
        return GitTrees.list(ws, BranchRules.requireValid(ref), path, properties.readMaxSize().toBytes());
    }

    public String readAt(UUID actorId, UUID projectId, String ref, String path) {
        Path ws = readyWorkspace(actorId, projectId);
        return GitTrees.read(ws, BranchRules.requireValid(ref), path, properties.readMaxSize().toBytes());
    }

    // Housekeeping ---------------------------------------------------------------------------------------

    /** Removes the repository files of a deleted project. */
    public void purge(UUID projectId) {
        locked(projectId, () -> {
            ScmPaths.deleteTree(paths.workspace(projectId));
            ScmPaths.deleteTree(paths.bareRepository(projectId));
            return null;
        });
        locks.remove(projectId);
    }

    @Override
    public boolean ready(UUID projectId) {
        return existingWorkspace(projectId).isPresent()
                && store.repository(projectId).map(r -> "READY".equals(r.syncStatus())).orElse(false);
    }

    @Override
    public Optional<String> headSha(UUID projectId) {
        return existingWorkspace(projectId).map(RepositoryService::head);
    }

    @Override
    public int pullRequestCount(UUID projectId) {
        return store.pullRequests(projectId).size();
    }

    // CommitLookup ---------------------------------------------------------------------------------

    @Override
    public Optional<String> resolve(UUID projectId, String shaOrPrefix) {
        if (shaOrPrefix == null || !shaOrPrefix.matches("[0-9a-f]{7,40}")) {
            return Optional.empty();
        }
        return existingWorkspace(projectId).flatMap(ws -> {
            try (org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(ws.toFile());
                    org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(git.getRepository())) {
                org.eclipse.jgit.lib.ObjectId id = git.getRepository().resolve(shaOrPrefix + "^{commit}");
                return id == null ? Optional.<String>empty() : Optional.of(walk.parseCommit(id).name());
            } catch (java.io.IOException | RuntimeException e) {
                return Optional.<String>empty();
            }
        });
    }

    @Override
    public boolean contains(UUID projectId, String descendant, String ancestor) {
        return existingWorkspace(projectId).map(ws -> {
            try (org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(ws.toFile());
                    org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(git.getRepository())) {
                org.eclipse.jgit.lib.ObjectId d = git.getRepository().resolve(descendant + "^{commit}");
                org.eclipse.jgit.lib.ObjectId a = git.getRepository().resolve(ancestor + "^{commit}");
                if (d == null || a == null) {
                    return false;
                }
                return walk.isMergedInto(walk.parseCommit(a), walk.parseCommit(d));
            } catch (java.io.IOException | RuntimeException e) {
                return false;
            }
        }).orElse(false);
    }
}
