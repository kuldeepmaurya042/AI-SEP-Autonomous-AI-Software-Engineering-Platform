package com.aisep.scm.infrastructure;

import com.aisep.project.api.RepositoryMode;
import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Local Git mode (FR-SCM-005): the project owns a bare repository in artifact storage; the working
 * copy clones from it and pushes back into it. Pull requests do not apply: the branch is delivered
 * in the repository and in the archive export.
 */
@Component
public class LocalProvider extends GitProviderSupport {

    public static final String DEFAULT_BRANCH = "main";

    private final ScmPaths paths;

    LocalProvider(ScmProperties properties, ScmPaths paths) {
        super(properties);
        this.paths = paths;
    }

    @Override
    public RepositoryMode mode() {
        return RepositoryMode.LOCAL;
    }

    @Override
    public Connection connect(ConnectionSettings settings) {
        return new Connection(settings, "local", "local");
    }

    @Override
    protected @Nullable CredentialsProvider credentials(Connection connection) {
        return null;
    }

    /** The project's bare repository, created empty on first use. */
    public RemoteRepository repositoryFor(UUID projectId, @Nullable String defaultBranch) {
        Path bare = paths.bareRepository(projectId);
        if (!Files.isDirectory(bare)) {
            try {
                Files.createDirectories(bare.getParent());
                Git.init().setBare(true).setDirectory(bare.toFile()).setInitialBranch(DEFAULT_BRANCH).call().close();
            } catch (IOException | GitAPIException e) {
                throw new ScmErrors.NotReady("REPOSITORY_UNAVAILABLE", "The local repository could not be created.");
            }
        }
        return new RemoteRepository(projectId.toString(), "Local repository", bare.toUri().toString(), null,
                defaultBranch == null ? DEFAULT_BRANCH : defaultBranch);
    }

    public Repository openBare(UUID projectId) throws IOException {
        return new FileRepositoryBuilder().setGitDir(paths.bareRepository(projectId).toFile()).setBare().setMustExist(true)
                .build();
    }

    @Override
    public void validateConnection(Connection connection) {
        // Always valid: there is nothing to connect to.
    }

    @Override
    public List<RemoteRepository> listRepositories(Connection connection) {
        return List.of();
    }

    @Override
    public RemoteRepository repository(Connection connection, String ref) {
        return repositoryFor(UUID.fromString(ref), null);
    }

    @Override
    public List<BranchInfo> listBranches(Connection connection, RemoteRepository repository) {
        List<BranchInfo> out = new ArrayList<>();
        try (Repository repo = openBare(UUID.fromString(repository.ref()))) {
            for (Ref r : repo.getRefDatabase().getRefsByPrefix(Constants.R_HEADS)) {
                String name = r.getName().substring(Constants.R_HEADS.length());
                out.add(new BranchInfo(name, r.getObjectId() == null ? "" : r.getObjectId().name(), false));
            }
        } catch (IOException e) {
            throw new ScmErrors.NotReady("REPOSITORY_UNAVAILABLE", "The local repository could not be read.");
        }
        return out;
    }

    @Override
    public PullRequestInfo createPullRequest(Connection connection, RemoteRepository repository, PullRequestSpec spec) {
        throw new com.aisep.shared.Errors.RuleViolation("NOT_APPLICABLE",
                "Local repositories have no pull requests; the branch is in the repository and in the archive export.");
    }
}
