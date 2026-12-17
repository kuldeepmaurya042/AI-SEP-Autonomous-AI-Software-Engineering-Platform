package com.aisep.scm.infrastructure;

import com.aisep.project.api.RepositoryMode;
import com.aisep.scm.domain.ScmErrors;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * GitHub and GitHub Enterprise Server (FR-SCM-002, -003). A GitHub App installation (preferred)
 * signs a JWT and exchanges it for an installation token valid for one hour, cached in memory; a
 * fine-grained personal access token is used as is. REST calls send {@code X-GitHub-Api-Version:
 * 2026-03-10}; Git over HTTPS uses {@code x-access-token} as the user name with the token as the
 * password.
 *
 * <p>Endpoints (GitHub REST API docs): {@code POST /app/installations/{id}/access_tokens},
 * {@code GET /installation/repositories}, {@code GET /user/repos}, {@code GET /repos/{owner}/{repo}},
 * {@code GET /repos/{owner}/{repo}/branches}, {@code POST /repos/{owner}/{repo}/pulls}.
 */
@Component
class GitHubProvider extends GitProviderSupport {

    static final String API_VERSION = "2026-03-10";
    private static final int PAGE = 100;
    private static final int MAX_PAGES = 10;

    private record CachedToken(String token, Instant expiresAt) {}

    private final ProviderHttp http;
    private final Clock clock;
    private final Map<String, CachedToken> installationTokens = new ConcurrentHashMap<>();

    GitHubProvider(ScmProperties properties, ProviderHttp http, Clock clock) {
        super(properties);
        this.http = http;
        this.clock = clock;
    }

    @Override
    public RepositoryMode mode() {
        return RepositoryMode.GITHUB;
    }

    @Override
    public Connection connect(ConnectionSettings s) {
        String base = normaliseBaseUrl(s.baseUrl(), "https://github.com");
        String host = URI.create(base).getHost();
        String api = host.equalsIgnoreCase("github.com") ? "https://api.github.com" : base + "/api/v3";
        switch (s.authType()) {
            case "GITHUB_APP" -> {
                if (blank(s.appId()) || blank(s.installationId()) || blank(s.secret())) {
                    throw new ScmErrors.UnsafeContent("CONNECTION_INCOMPLETE",
                            "A GitHub App needs its app ID, the installation ID and the private key.");
                }
                if (!s.installationId().matches("\\d{1,20}")) {
                    throw new ScmErrors.UnsafeContent("CONNECTION_INCOMPLETE", "The installation ID is a number.");
                }
                GitHubAppJwt.privateKey(s.secret());
            }
            case "GITHUB_PAT" -> {
                if (blank(s.secret())) {
                    throw new ScmErrors.UnsafeContent("CONNECTION_INCOMPLETE", "Enter the fine-grained personal access token.");
                }
            }
            default -> throw new ScmErrors.UnsafeContent("INVALID_AUTH_TYPE",
                    "GitHub connects with a GitHub App or a fine-grained personal access token.");
        }
        return new Connection(s, base, api);
    }

    private static boolean blank(@Nullable String s) {
        return s == null || s.isBlank();
    }

    /** The token for REST and Git calls: the installation token (renewed 5 minutes before expiry) or the PAT. */
    String token(Connection c) {
        ConnectionSettings s = c.settings();
        if (!"GITHUB_APP".equals(s.authType())) {
            return s.secret();
        }
        String key = c.apiUrl() + "|" + s.appId() + "|" + s.installationId() + "|" + Integer.toHexString(s.secret().hashCode());
        Instant now = clock.instant();
        CachedToken cached = installationTokens.get(key);
        if (cached != null && cached.expiresAt().isAfter(now.plusSeconds(300))) {
            return cached.token();
        }
        String jwt = GitHubAppJwt.create(s.appId(), s.secret(), now);
        JsonNode body = http.send("GitHub", "POST", c.apiUrl() + "/app/installations/" + s.installationId() + "/access_tokens",
                headers("Bearer " + jwt), Map.of()).body();
        String token = body.path("token").asString("");
        if (token.isEmpty()) {
            throw new ScmErrors.ProviderError("GitHub did not return an installation token.");
        }
        Instant expires;
        try {
            expires = Instant.parse(body.path("expires_at").asString(""));
        } catch (RuntimeException e) {
            expires = now.plusSeconds(3000);
        }
        installationTokens.put(key, new CachedToken(token, expires));
        return token;
    }

    private static Map<String, String> headers(String authorization) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/vnd.github+json");
        h.put("X-GitHub-Api-Version", API_VERSION);
        h.put("Authorization", authorization);
        return h;
    }

    private JsonNode get(Connection c, String path) {
        return http.send("GitHub", "GET", c.apiUrl() + path, headers("Bearer " + token(c)), null).body();
    }

    @Override
    protected @Nullable CredentialsProvider credentials(Connection connection) {
        return new UsernamePasswordCredentialsProvider("x-access-token", token(connection));
    }

    @Override
    public void validateConnection(Connection connection) {
        if ("GITHUB_APP".equals(connection.settings().authType())) {
            token(connection);
        } else {
            get(connection, "/user/repos?per_page=1");
        }
    }

    @Override
    public List<RemoteRepository> listRepositories(Connection c) {
        boolean app = "GITHUB_APP".equals(c.settings().authType());
        List<RemoteRepository> out = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode body = app ? get(c, "/installation/repositories?per_page=" + PAGE + "&page=" + page).path("repositories")
                    : get(c, "/user/repos?per_page=" + PAGE + "&page=" + page + "&sort=full_name");
            for (JsonNode r : body) {
                try {
                    out.add(repository(c, r));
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

    private RemoteRepository repository(Connection c, JsonNode r) {
        return new RemoteRepository(r.path("full_name").asString(), r.path("full_name").asString(),
                checkCloneUrl(r.path("clone_url").asString(""), c.baseUrl()), r.path("html_url").asString(null),
                r.path("default_branch").asString("main"));
    }

    @Override
    public RemoteRepository repository(Connection c, String ref) {
        if (!ref.matches("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")) {
            throw new ScmErrors.UnsafeContent("INVALID_REPOSITORY", "A GitHub repository is named owner/name.");
        }
        return repository(c, get(c, "/repos/" + ref));
    }

    @Override
    public List<BranchInfo> listBranches(Connection c, RemoteRepository repository) {
        List<BranchInfo> out = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode body = get(c, "/repos/" + repository.ref() + "/branches?per_page=" + PAGE + "&page=" + page);
            for (JsonNode b : body) {
                out.add(new BranchInfo(b.path("name").asString(), b.path("commit").path("sha").asString(""),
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
        body.put("title", spec.title());
        body.put("head", spec.sourceBranch());
        body.put("base", spec.targetBranch());
        body.put("body", spec.body());
        JsonNode r = http.send("GitHub", "POST", c.apiUrl() + "/repos/" + repository.ref() + "/pulls",
                headers("Bearer " + token(c)), body).body();
        return new PullRequestInfo(r.path("number").asLong(), r.path("html_url").asString(""), r.path("state").asString("open"));
    }
}
