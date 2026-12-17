package com.aisep.scm.infrastructure;

import com.aisep.scm.application.SourceControlProvider;
import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.jspecify.annotations.Nullable;

/**
 * The JGit half of every provider: clone, fetch, branches, commits, push and history over the
 * transport the subclass authenticates. Credentials are passed per call and never written to the
 * working copy's configuration. Commits never run hooks.
 */
abstract class GitProviderSupport implements SourceControlProvider {

    protected final ScmProperties properties;

    GitProviderSupport(ScmProperties properties) {
        this.properties = properties;
    }

    /** In-memory credentials for one transport call, or null when none are needed. */
    protected abstract @Nullable CredentialsProvider credentials(Connection connection);

    protected int timeoutSeconds() {
        return (int) Math.max(5, properties.gitTimeout().toSeconds());
    }

    /** Checks that a clone URL belongs to the configured host and uses HTTPS (FR-SCM-008: no token to a foreign host). */
    protected String checkCloneUrl(String cloneUrl, String baseUrl) {
        try {
            URI clone = new URI(cloneUrl);
            URI base = new URI(baseUrl);
            String scheme = clone.getScheme() == null ? "" : clone.getScheme().toLowerCase(Locale.ROOT);
            boolean schemeOk = scheme.equals("https") || (scheme.equals("http") && properties.allowInsecureHttp());
            if (!schemeOk || clone.getHost() == null || base.getHost() == null
                    || !clone.getHost().equalsIgnoreCase(base.getHost()) || clone.getUserInfo() != null) {
                throw new ScmErrors.ProviderError("The provider returned a clone URL on another host or without HTTPS; it was not used.");
            }
            return clone.toString();
        } catch (URISyntaxException e) {
            throw new ScmErrors.ProviderError("The provider returned an invalid clone URL.");
        }
    }

    /** Normalises a configured base URL: scheme and host required, HTTPS unless insecure HTTP is allowed for tests. */
    protected String normaliseBaseUrl(@Nullable String configured, String fallback) {
        String url = configured == null || configured.isBlank() ? fallback : configured.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !(scheme.equals("https") || (scheme.equals("http") && properties.allowInsecureHttp()))) {
                throw new ScmErrors.UnsafeContent("INVALID_BASE_URL", "The server URL must be an https:// address.");
            }
        } catch (URISyntaxException e) {
            throw new ScmErrors.UnsafeContent("INVALID_BASE_URL", "The server URL is not a valid address.");
        }
        return url;
    }

    @Override
    public void cloneRepository(Connection connection, RemoteRepository repository, Path workdir) {
        if (Files.exists(workdir)) {
            throw new IllegalStateException("Working copy already exists: " + workdir);
        }
        try (Git git = Git.cloneRepository().setURI(transportUrl(repository)).setDirectory(workdir.toFile())
                .setCredentialsProvider(credentials(connection)).setTimeout(timeoutSeconds()).setCloneAllBranches(true)
                .call()) {
            Repository repo = git.getRepository();
            if (repo.resolve("refs/remotes/origin/" + repository.defaultBranch()) != null
                    && !repository.defaultBranch().equals(repo.getBranch())) {
                createBranch(workdir, repository.defaultBranch(), "origin/" + repository.defaultBranch());
            }
        } catch (GitAPIException e) {
            throw transportError("clone", e);
        } catch (IOException e) {
            throw new ScmErrors.ProviderError("The working copy could not be prepared.", e);
        }
    }

    /** The URL JGit connects to; the local provider overrides it with the bare repository path. */
    protected String transportUrl(RemoteRepository repository) {
        return repository.cloneUrl();
    }

    @Override
    public void fetch(Connection connection, RemoteRepository repository, Path workdir) {
        try (Git git = Git.open(workdir.toFile())) {
            git.fetch().setRemote("origin").setCredentialsProvider(credentials(connection)).setTimeout(timeoutSeconds())
                    .setRemoveDeletedRefs(true).call();
        } catch (GitAPIException e) {
            throw transportError("fetch", e);
        } catch (IOException e) {
            throw new ScmErrors.NotReady("WORKSPACE_MISSING", "The working copy is missing; synchronise the repository.");
        }
    }

    @Override
    public void createBranch(Path workdir, String name, @Nullable String from) {
        try (Git git = Git.open(workdir.toFile())) {
            Repository repo = git.getRepository();
            if (repo.findRef(Constants.R_HEADS + name) != null) {
                if (!name.equals(repo.getBranch())) {
                    git.checkout().setName(name).call();
                }
                return;
            }
            if (repo.resolve(Constants.HEAD) == null && from == null) {
                git.checkout().setOrphan(true).setName(name).call();
                return;
            }
            String start = from == null ? null : resolveName(repo, from);
            git.checkout().setCreateBranch(true).setName(name).setStartPoint(start).call();
        } catch (GitAPIException | IOException e) {
            throw new ScmErrors.UnsafeContent("BRANCH_FAILED", "The branch could not be created or checked out: "
                    + safeMessage(e));
        }
    }

    private static String resolveName(Repository repo, String from) throws IOException {
        for (String candidate : List.of(Constants.R_HEADS + from, Constants.R_REMOTES + from,
                Constants.R_REMOTES + "origin/" + from)) {
            if (repo.findRef(candidate) != null) {
                return candidate;
            }
        }
        ObjectId id = repo.resolve(from);
        if (id == null) {
            throw new ScmErrors.UnsafeContent("UNKNOWN_REF", "\"" + from + "\" is not a branch or commit of this repository.");
        }
        return id.name();
    }

    @Override
    public CommitInfo commitChanges(Path workdir, String message, PersonIdent identity) {
        try (Git git = Git.open(workdir.toFile())) {
            git.add().addFilepattern(".").call();
            git.add().addFilepattern(".").setUpdate(true).call();
            Status status = git.status().call();
            if (status.getAdded().isEmpty() && status.getChanged().isEmpty() && status.getRemoved().isEmpty()) {
                throw new ScmErrors.UnsafeContent("NOTHING_TO_COMMIT", "There are no changes to commit.");
            }
            RevCommit c = git.commit().setMessage(message).setAuthor(identity).setCommitter(identity).setSign(false)
                    .setNoVerify(true).call();
            return info(c);
        } catch (GitAPIException | IOException e) {
            throw new ScmErrors.UnsafeContent("COMMIT_FAILED", "The commit failed: " + safeMessage(e));
        }
    }

    @Override
    public PushOutcome pushChanges(Connection connection, RemoteRepository repository, Path workdir, String branch,
            boolean force) {
        try (Git git = Git.open(workdir.toFile())) {
            ObjectId head = git.getRepository().resolve(Constants.R_HEADS + branch);
            if (head == null) {
                throw new ScmErrors.UnsafeContent("UNKNOWN_BRANCH", "The branch " + branch + " has no commits in the working copy.");
            }
            String spec = (force ? "+" : "") + Constants.R_HEADS + branch + ":" + Constants.R_HEADS + branch;
            Iterable<PushResult> results = git.push().setRemote("origin").setRefSpecs(new RefSpec(spec))
                    .setCredentialsProvider(credentials(connection)).setTimeout(timeoutSeconds()).call();
            for (PushResult r : results) {
                for (RemoteRefUpdate u : r.getRemoteUpdates()) {
                    switch (u.getStatus()) {
                        case OK, UP_TO_DATE -> {
                            return new PushOutcome(true, u.getStatus().name(), head.name(), null);
                        }
                        default -> {
                            String reason = u.getMessage() == null ? u.getStatus().name() : u.getMessage();
                            return new PushOutcome(false, u.getStatus().name(), head.name(), reason);
                        }
                    }
                }
            }
            return new PushOutcome(false, "NOT_ATTEMPTED", head.name(), "The provider reported no result.");
        } catch (GitAPIException e) {
            throw transportError("push", e);
        } catch (IOException e) {
            throw new ScmErrors.NotReady("WORKSPACE_MISSING", "The working copy is missing; synchronise the repository.");
        }
    }

    @Override
    public void deleteBranch(Connection connection, RemoteRepository repository, Path workdir, String branch) {
        try (Git git = Git.open(workdir.toFile())) {
            Iterable<PushResult> results = git.push().setRemote("origin")
                    .setRefSpecs(new RefSpec(":" + Constants.R_HEADS + branch))
                    .setCredentialsProvider(credentials(connection)).setTimeout(timeoutSeconds()).call();
            for (PushResult r : results) {
                for (RemoteRefUpdate u : r.getRemoteUpdates()) {
                    if (u.getStatus() != RemoteRefUpdate.Status.OK && u.getStatus() != RemoteRefUpdate.Status.NON_EXISTING) {
                        throw new ScmErrors.ProviderError("The provider refused to delete the branch: "
                                + (u.getMessage() == null ? u.getStatus().name() : u.getMessage()));
                    }
                }
            }
            Repository repo = git.getRepository();
            if (repo.findRef(Constants.R_HEADS + branch) != null && !branch.equals(repo.getBranch())) {
                git.branchDelete().setBranchNames(branch).setForce(true).call();
            }
        } catch (GitAPIException e) {
            throw transportError("delete branch", e);
        } catch (IOException e) {
            throw new ScmErrors.NotReady("WORKSPACE_MISSING", "The working copy is missing; synchronise the repository.");
        }
    }

    @Override
    public List<CommitInfo> getCommitHistory(Path workdir, String ref, int limit) {
        try (Git git = Git.open(workdir.toFile())) {
            Repository repo = git.getRepository();
            ObjectId start = repo.resolve(resolveName(repo, ref));
            if (start == null) {
                return List.of();
            }
            List<CommitInfo> out = new ArrayList<>();
            for (RevCommit c : git.log().add(start).setMaxCount(Math.max(1, Math.min(limit, 500))).call()) {
                out.add(info(c));
            }
            return out;
        } catch (GitAPIException | IOException e) {
            throw new ScmErrors.NotReady("WORKSPACE_MISSING", "The working copy is missing; synchronise the repository.");
        }
    }

    static CommitInfo info(RevCommit c) {
        PersonIdent a = c.getAuthorIdent();
        return new CommitInfo(c.name(), c.getShortMessage(), c.getFullMessage(), a.getName(), a.getEmailAddress(),
                Instant.ofEpochSecond(c.getCommitTime()));
    }

    /** Branch names of the working copy and its remote-tracking refs, with their commits. */
    static List<Ref> refs(Repository repo) throws IOException {
        return repo.getRefDatabase().getRefsByPrefix(Constants.R_REFS);
    }

    private ScmErrors.ProviderError transportError(String what, GitAPIException e) {
        String msg = safeMessage(e);
        if (e instanceof TransportException && msg.toLowerCase(Locale.ROOT).contains("not authorized")) {
            return new ScmErrors.ProviderError("The provider refused the credential during " + what + ".", e);
        }
        return new ScmErrors.ProviderError("Git " + what + " failed: " + msg, e);
    }

    /** Exception text without URLs that could carry user info. */
    static String safeMessage(Exception e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        m = m.replaceAll("://[^/@\\s]*@", "://");
        return m.length() > 300 ? m.substring(0, 300) + "…" : m;
    }
}
