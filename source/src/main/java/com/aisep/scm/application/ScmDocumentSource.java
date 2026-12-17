package com.aisep.scm.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.aisep.documents.spi.DocumentSource;
import com.aisep.scm.infrastructure.JdbcScmStore;
import com.aisep.scm.infrastructure.JdbcScmStore.OperationRow;
import com.aisep.traceability.spi.TraceSource;

/**
 * Source control records for generated documents and trace links: the repository and the commit it
 * is at, the commit history of the current branch and pull requests. Their version is the head
 * commit, so a new commit flags the documents built on them for review (FR-DGN-008). Commits are
 * linked to the job that made them, which joins them to tasks.
 */
@Component
class ScmDocumentSource implements DocumentSource, TraceSource {

    static final int MAX_COMMITS = 500;
    private static final String NO_REPOSITORY = "The project has no repository with commits yet.";

    private final RepositoryService repositories;
    private final JdbcScmStore store;

    ScmDocumentSource(RepositoryService repositories, JdbcScmStore store) {
        this.repositories = repositories;
        this.store = store;
    }

    @Override
    public Set<String> datasets() {
        return Set.of("scm.repository", "scm.commits", "scm.pull_requests");
    }

    private String head(UUID projectId) {
        return repositories.headSha(projectId).orElse("none");
    }

    @Override
    public String version(UUID projectId, String name) {
        // Cheap: the head commit decides; pull requests also count.
        return switch (name) {
            case "scm.pull_requests" -> head(projectId) + ":" + repositories.pullRequestCount(projectId);
            default -> head(projectId);
        };
    }

    @Override
    public Map<String, String> context(UUID projectId) {
        return repositories.headSha(projectId).map(sha -> Map.of("commitSha", sha)).orElse(Map.of());
    }

    @Override
    public Optional<Dataset> dataset(UUID projectId, String name) {
        return Optional.ofNullable(switch (name) {
            case "scm.repository" -> repository(projectId);
            case "scm.commits" -> commits(projectId);
            case "scm.pull_requests" -> pullRequests(projectId);
            default -> null;
        });
    }

    private Dataset repository(UUID projectId) {
        Optional<String> sha = repositories.headSha(projectId);
        if (sha.isEmpty()) {
            return Dataset.unavailable("scm.repository", "Repository", NO_REPOSITORY);
        }
        RepositoryService.RepositoryView v = repositories.view(projectId);
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("Provider", v.provider()));
        rows.add(List.of("Repository", v.repository() == null ? "" : v.repository()));
        rows.add(List.of("Default branch", v.defaultBranch() == null ? "" : v.defaultBranch()));
        rows.add(List.of("Current branch", v.currentBranch() == null ? "" : v.currentBranch()));
        rows.add(List.of("Commit", sha.get()));
        rows.add(List.of("Synchronized", v.syncStatus() + (v.syncedAt() == null ? "" : " at " + v.syncedAt())));
        return Dataset.table("scm.repository", "Repository", List.of("Item", "Value"), rows, List.of("commit:" + sha.get()))
                .withVersion(sha.get());
    }

    private Dataset commits(UUID projectId) {
        List<SourceControlProvider.CommitInfo> history = repositories.history(projectId, MAX_COMMITS);
        if (history.isEmpty()) {
            return Dataset.unavailable("scm.commits", "Commits", NO_REPOSITORY);
        }
        List<List<String>> rows = history.stream().map(c -> List.of(c.sha().substring(0, Math.min(12, c.sha().length())),
                c.time().toString().substring(0, 10), c.authorName(), c.subject())).toList();
        return Dataset.table("scm.commits", "Commits on " + (repositories.view(projectId).currentBranch() == null ? "the branch"
                : repositories.view(projectId).currentBranch()) + (history.size() == MAX_COMMITS ? " (latest " + MAX_COMMITS + ")"
                        : ""), List.of("Commit", "Date", "Author", "Subject"), rows, List.of()).withVersion(head(projectId));
    }

    private Dataset pullRequests(UUID projectId) {
        if (repositories.headSha(projectId).isEmpty()) {
            return Dataset.unavailable("scm.pull_requests", "Pull requests", NO_REPOSITORY);
        }
        List<List<String>> rows = repositories.pullRequests(projectId).stream().map(p -> List.of("#" + p.number(), p.title(),
                p.sourceBranch() + " → " + p.targetBranch(), p.headSha().substring(0, Math.min(12, p.headSha().length())),
                p.createdAt().toString().substring(0, 10), p.url())).toList();
        return Dataset.table("scm.pull_requests", "Pull requests", List.of("Number", "Title", "Branches", "Head", "Opened", "URL"),
                rows, List.of()).withVersion(version(projectId, "scm.pull_requests"));
    }

    @Override
    public List<Link> links(UUID projectId) {
        List<Link> out = new ArrayList<>();
        for (OperationRow op : store.operations(projectId, 100_000)) {
            if ("SCM_COMMIT".equals(op.operation()) && "SUCCESS".equals(op.result()) && op.commitSha() != null
                    && op.jobId() != null) {
                out.add(new Link("COMMIT", op.commitSha(), "JOB", op.jobId().toString(), "MADE_BY", op.detail()));
            }
        }
        return out;
    }

    @Override
    public List<Node> nodes(UUID projectId) {
        return repositories.history(projectId, MAX_COMMITS).stream().map(c -> new Node("COMMIT", c.sha(), c.subject(), ""))
                .toList();
    }
}
