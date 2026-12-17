package com.aisep.scm.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.scm.application.SourceControlProvider.CommitInfo;
import com.aisep.scm.infrastructure.ScmProperties;
import com.aisep.scm.infrastructure.WorkspaceFileSystem;
import com.aisep.shared.AisepException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Source tools for agents (SDD 6.4): reading tools return files as untrusted data in the
 * SOURCE_CODE scope; writing tools need CODE_WRITE, commits GIT_COMMIT and pull requests
 * GIT_PUSH_FEATURE. They work on the project's working copy only, through {@link WorkspaceFileSystem}.
 */
@Component
class ScmTools implements ToolProvider {

    private static final Set<ContentScope> SOURCE = Set.of(ContentScope.SOURCE_CODE);

    private final RepositoryService repositories;
    private final ScmProperties properties;
    private final JsonMapper json;

    ScmTools(RepositoryService repositories, ScmProperties properties, JsonMapper json) {
        this.repositories = repositories;
        this.properties = properties;
        this.json = json;
    }

    @Override
    public List<Tool> tools() {
        String prefix = properties.featureBranchPrefix();
        return List.of(
                new Tool("list_files", "Lists files and folders of the project's working copy.", """
                        {"type":"object","properties":{
                          "path":{"type":"string","description":"Folder relative to the repository root; empty for the root"},
                          "recursive":{"type":"boolean","description":"Include sub-folders (at most 500 entries)"}}}""",
                        Operation.SOURCE_READ, SOURCE),
                new Tool("read_file", "Reads a text file of the working copy, optionally a range of lines.", """
                        {"type":"object","properties":{
                          "path":{"type":"string"},
                          "startLine":{"type":"integer","minimum":1},
                          "endLine":{"type":"integer","minimum":1}},"required":["path"]}""",
                        Operation.SOURCE_READ, SOURCE),
                new Tool("search_files", "Searches text files of the working copy for a string or regular expression.", """
                        {"type":"object","properties":{
                          "query":{"type":"string"},
                          "regex":{"type":"boolean","description":"Treat query as a Java regular expression"},
                          "path":{"type":"string","description":"Folder to search; empty for everything"}},"required":["query"]}""",
                        Operation.SOURCE_READ, SOURCE),
                new Tool("write_file", "Creates or replaces a text file in the working copy.", """
                        {"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},
                         "required":["path","content"]}""",
                        Operation.CODE_WRITE, Set.of()),
                new Tool("edit_file", "Replaces exactly one occurrence of oldText with newText in a file.", """
                        {"type":"object","properties":{"path":{"type":"string"},"oldText":{"type":"string"},
                          "newText":{"type":"string"}},"required":["path","oldText","newText"]}""",
                        Operation.CODE_WRITE, Set.of()),
                new Tool("delete_file", "Deletes a file of the working copy.", """
                        {"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}""",
                        Operation.CODE_WRITE, Set.of()),
                new Tool("commit_changes", "Commits all changes of the working copy on a feature branch (names start with "
                        + prefix + "); the branch is created from the current commit when it does not exist.", """
                        {"type":"object","properties":{"message":{"type":"string"},
                          "branch":{"type":"string","description":"Feature branch, e.g. %sadd-login"}},
                         "required":["message","branch"]}""".formatted(prefix),
                        Operation.GIT_COMMIT, Set.of()),
                new Tool("open_pull_request", "Pushes a feature branch and opens a pull/merge request into the default branch."
                        + " The description lists the requirements, task and evidence you give.", """
                        {"type":"object","properties":{"branch":{"type":"string"},"title":{"type":"string"},
                          "summary":{"type":"string"},
                          "requirementKeys":{"type":"array","items":{"type":"string"},"description":"e.g. FR-001"},
                          "task":{"type":"string","description":"The task this work implements"},
                          "evidence":{"type":"array","items":{"type":"string"},"description":"Test runs, reports, reviews"}},
                         "required":["branch","title"]}""",
                        Operation.GIT_PUSH_FEATURE, Set.of()));
    }

    @Override
    public Result execute(Invocation call) {
        JsonNode in = json.readTree(call.inputJson());
        try {
            return switch (call.toolKey()) {
                case "list_files" -> list(call, in);
                case "read_file" -> read(call, in);
                case "search_files" -> search(call, in);
                case "write_file" -> {
                    long n = repositories.writableFiles(call.userId(), call.projectId()).write(text(in, "path"), text(in, "content"));
                    yield Result.platform("Wrote " + text(in, "path") + " (" + n + " bytes). Commit with commit_changes.");
                }
                case "edit_file" -> {
                    repositories.writableFiles(call.userId(), call.projectId())
                            .edit(text(in, "path"), text(in, "oldText"), in.path("newText").asString(""));
                    yield Result.platform("Edited " + text(in, "path") + ".");
                }
                case "delete_file" -> {
                    repositories.writableFiles(call.userId(), call.projectId()).delete(text(in, "path"));
                    yield Result.platform("Deleted " + text(in, "path") + ".");
                }
                case "commit_changes" -> {
                    CommitInfo c = repositories.commit(call.userId(), call.projectId(), call.jobId(), text(in, "message"),
                            text(in, "branch"));
                    yield Result.platform("Committed " + c.sha() + " on " + text(in, "branch") + ": " + c.subject());
                }
                case "open_pull_request" -> {
                    RepositoryService.PullRequestResult pr = repositories.openPullRequest(call.userId(), call.projectId(),
                            call.jobId(), call.sessionId(), text(in, "title"), in.path("summary").asString(null),
                            text(in, "branch"), strings(in.path("requirementKeys")), in.path("task").asString(null),
                            strings(in.path("evidence")));
                    yield Result.platform(pr.message());
                }
                default -> Result.error("Unknown tool " + call.toolKey());
            };
        } catch (AisepException e) {
            return Result.error("Not done: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error("Not done: " + e.getMessage());
        }
    }

    private static String text(JsonNode in, String field) {
        JsonNode v = in.path(field);
        if (!v.isString()) {
            throw new IllegalArgumentException("\"" + field + "\" is required.");
        }
        return v.asString();
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        if (array.isArray()) {
            for (JsonNode v : array) {
                if (v.isString()) {
                    out.add(v.asString());
                }
            }
        }
        return out;
    }

    private Result list(Invocation call, JsonNode in) {
        String path = in.path("path").asString("");
        List<WorkspaceFileSystem.Entry> entries = repositories.files(call.userId(), call.projectId())
                .list(path, in.path("recursive").asBoolean(false), 501);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (WorkspaceFileSystem.Entry e : entries) {
            if (++n > 500) {
                sb.append("… more entries; list a sub-folder.\n");
                break;
            }
            sb.append(e.directory() ? e.path() + "/" : e.path() + " (" + e.size() + " bytes)").append('\n');
        }
        if (entries.isEmpty()) {
            sb.append("(empty)\n");
        }
        return Result.data(sb.toString(), "repository", path.isEmpty() ? "/" : path, SOURCE);
    }

    private Result read(Invocation call, JsonNode in) {
        String path = text(in, "path");
        int start = in.path("startLine").asInt(1);
        Integer end = in.path("endLine").isNumber() ? in.path("endLine").asInt() : null;
        WorkspaceFileSystem.TextSlice slice = repositories.files(call.userId(), call.projectId()).read(path, start, end);
        String header = "Lines " + slice.firstLine() + "-" + slice.lastLine() + " of " + slice.totalLines() + "\n";
        return Result.data(header + slice.content(), "repository", slice.path(), SOURCE);
    }

    private Result search(Invocation call, JsonNode in) {
        List<WorkspaceFileSystem.Match> matches = repositories.files(call.userId(), call.projectId())
                .search(text(in, "query"), in.path("regex").asBoolean(false), in.path("path").asString(""),
                        properties.searchMaxResults());
        StringBuilder sb = new StringBuilder();
        for (WorkspaceFileSystem.Match m : matches) {
            sb.append(m.path()).append(':').append(m.line()).append(": ").append(m.text()).append('\n');
        }
        if (matches.isEmpty()) {
            sb.append("No matches.\n");
        } else if (matches.size() >= properties.searchMaxResults()) {
            sb.append("… stopped at ").append(matches.size()).append(" matches; narrow the search.\n");
        }
        return Result.data(sb.toString(), "repository", "search", SOURCE);
    }
}
