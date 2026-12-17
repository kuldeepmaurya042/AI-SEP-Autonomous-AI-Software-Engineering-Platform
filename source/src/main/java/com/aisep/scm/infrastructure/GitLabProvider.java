package com.aisep.scm.infrastructure;

import com.aisep.project.api.RepositoryMode;
import com.aisep.scm.domain.ScmErrors;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * GitLab.com and self-managed GitLab with a project or group access token (FR-SCM-004). REST v4
 * with the {@code PRIVATE-TOKEN} header; Git over HTTPS with the token as password and
 * {@code oauth2} as user name.
 *
 * <p>Endpoints (GitLab REST API v4 docs): {@code GET /projects?membership=true},
 * {@code GET /projects/:id}, {@code GET /projects/:id/repository/branches},
 * {@code POST /projects/:id/merge_requests}.
 */
@Component
class GitLabProvider extends GitProviderSupport {

    private static final int PAGE = 100;
    private static final int MAX_PAGES = 10;

    private final ProviderHttp http;

    GitLabProvider(ScmProperties properties, ProviderHttp http) {
        super(properties);
        this.http = http;
    }

    @Override
    public RepositoryMode mode() {
        return RepositoryMode.GITLAB;
    }

    @Override
    public Connection connect(ConnectionSettings s) {
        if (!"GITLAB_TOKEN".equals(s.authType())) {
            throw new ScmErrors.UnsafeContent("INVALID_AUTH_TYPE", "GitLab connects with a project or group access token.");
        }
        if (s.secret() == null || s.secret().isBlank()) {
            throw new ScmErrors.UnsafeContent("CONNECTION_INCOMPLETE", "Enter the project or group access token.");
        }
        String base = normaliseBaseUrl(s.baseUrl(), "https://gitlab.com");
        return new Connection(s, base, base + "/api/v4");
    }

    private Map<String, String> headers(Connection c) {
        return Map.of("PRIVATE-TOKEN", c.settings().secret(), "Accept", "application/json");
    }

    private JsonNode get(Connection c, String path) {
        return http.send("GitLab", "GET", c.apiUrl() + path, headers(c), null).body();
    }

    private static String id(String ref) {
        return URLEncoder.encode(ref, StandardCharsets.UTF_8);
    }

    @Override
    protected @Nullable CredentialsProvider credentials(Connection connection) {
        return new UsernamePasswordCredentialsProvider("oauth2", connection.settings().secret());
    }

    @Override
    public void validateConnection(Connection connection) {
        get(connection, "/projects?membership=true&simple=true&per_page=1");
    }

    @Override
    public List<RemoteRepository> listRepositories(Connection c) {
        List<RemoteRepository> out = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode body = get(c, "/projects?membership=true&simple=true&order_by=path&sort=asc&per_page=" + PAGE
                    + "&page=" + page);
            for (JsonNode p : body) {
                try {
                    out.add(repository(c, p));
                } catch (ScmErrors.ProviderError foreignHost) {
                    // A repository whose clone URL is on another host is not offered (FR-SCM-008).
                }
            }
            if (body.size() < PAGE) {
                break;
            }
        }
        return out;
    }

    private RemoteRepository repository(Connection c, JsonNode p) {
        String path = p.path("path_with_namespace").asString();
        return new RemoteRepository(path, path, checkCloneUrl(p.path("http_url_to_repo").asString(""), c.baseUrl()),
                p.path("web_url").asString(null), p.path("default_branch").asString("main"));
    }

    @Override
    public RemoteRepository repository(Connection c, String ref) {
        if (!ref.matches("[A-Za-z0-9_.\\-/]{1,255}") || ref.contains("..")) {
            throw new ScmErrors.UnsafeContent("INVALID_REPOSITORY", "A GitLab project is named group/project.");
        }
        return repository(c, get(c, "/projects/" + id(ref)));
    }

    @Override
    public List<BranchInfo> listBranches(Connection c, RemoteRepository repository) {
        List<BranchInfo> out = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode body = get(c, "/projects/" + id(repository.ref()) + "/repository/branches?per_page=" + PAGE + "&page=" + page);
            for (JsonNode b : body) {
                out.add(new BranchInfo(b.path("name").asString(), b.path("commit").path("id").asString(""),
                        b.path("protected").asBoolean(false)));
            }
            if (body.size() < PAGE) {
                break;
            }
        }
        return out;
    }

    @Override
    public PullRequestInfo createPullRequest(Connection c, RemoteRepository repository, PullRequestSpec spec) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("source_branch", spec.sourceBranch());
        body.put("target_branch", spec.targetBranch());
        body.put("title", spec.title());
        body.put("description", spec.body());
        JsonNode r = http.send("GitLab", "POST", c.apiUrl() + "/projects/" + id(repository.ref()) + "/merge_requests",
                headers(c), body).body();
        return new PullRequestInfo(r.path("iid").asLong(), r.path("web_url").asString(""), r.path("state").asString("opened"));
    }
}
