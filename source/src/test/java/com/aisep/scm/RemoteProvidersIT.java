package com.aisep.scm;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.ContentScope;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.scm.infrastructure.GitHubAppJwtTest;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.GitHttpServer;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * GitHub (App installation) and GitLab (project token) adapters against recorded-format REST
 * responses (WireMock) and a real smart-HTTP Git server (FR-SCM-002, -004, -007, -008, -009, -012).
 * The live services are NOT_LIVE_VERIFIED: no test credentials are configured (FR-SCM-016).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@ExtendWith(OutputCaptureExtension.class)
class RemoteProvidersIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("scmremote");
    private static final WireMockServer API = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
    private static final String INSTALLATION_TOKEN = "ghs_installation_token_for_test_0001";
    private static final String GITLAB_TOKEN = "glpat-test-secret-0002";
    private static final Path GIT_ROOT;
    private static final GitHttpServer GIT;
    private static final KeyPair APP_KEY;

    static {
        API.start();
        try {
            GIT_ROOT = Files.createTempDirectory("git-server-");
            APP_KEY = keys();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        GIT = GitHttpServer.start(GIT_ROOT, Set.of(Map.entry("x-access-token", INSTALLATION_TOKEN),
                Map.entry("oauth2", GITLAB_TOKEN)));
        GIT.createRepository("acme/shop.git", Map.of("README.md", "# Shop\n", "src/App.java", "class App {}\n"));
        GIT.createRepository("acme/lab.git", Map.of("README.md", "# Lab\n"));
    }

    private static KeyPair keys() throws Exception {
        java.security.KeyPairGenerator g = java.security.KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("aisep.scm.allow-insecure-http", "true");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        API.stop();
        GIT.close();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired Capabilities capabilities;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired OptInService optIns;
    @Autowired List<ToolProvider> toolProviders;
    @Autowired JdbcClient jdbc;

    private record Setup(UserSummary owner, UserSummary dev, UUID project, TestHttp o, TestHttp d) {}

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private Setup setup(String mode) {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        TestHttp o = login(owner);
        UUID project = UUID.fromString(o.post("/api/v1/projects", Map.of("name", mode + " " + UUID.randomUUID().toString().substring(0, 4),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", mode)).json().get("id").asString());
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", dev.id().toString(), "role", "CONTRIBUTOR"));
        int disclosure = optIns.currentDisclosure().version();
        optIns.approve(admin.id(), optIns.request(owner.id(), project, ContentScope.SOURCE_CODE, disclosure).optInId(), disclosure, null);
        lifecycle.transition(project, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "t");
        lifecycle.transition(project, ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING, null, "t");
        lifecycle.transition(project, ProjectState.BASELINE_PENDING, ProjectState.BASELINED, null, "t");
        lifecycle.transition(project, ProjectState.BASELINED, ProjectState.IN_PROGRESS, null, "t");
        return new Setup(owner, dev, project, o, login(dev));
    }

    private ToolProvider.Result tool(Setup s, String key, String inputJson) {
        ToolProvider tools = toolProviders.stream().filter(p -> p.tools().stream().anyMatch(t -> t.key().equals("write_file")))
                .findFirst().orElseThrow();
        return tools.execute(new ToolProvider.Invocation(UUID.randomUUID(), UUID.randomUUID(), s.project(), s.dev().id(),
                "DEVELOPER", key, inputJson));
    }

    private static String repoJson(String fullName, String cloneUrl) {
        return """
                {"id":1,"full_name":"%s","clone_url":"%s","html_url":"https://github.example/%s","default_branch":"main"}"""
                .formatted(fullName, cloneUrl, fullName);
    }

    private JsonNode awaitSync(TestHttp http, UUID project) {
        JsonNode[] last = new JsonNode[1];
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            last[0] = http.get("/api/v1/projects/" + project + "/repository").json();
            return List.of("READY", "FAILED").contains(last[0].get("syncStatus").asString());
        });
        return last[0];
    }

    private static String commitMessage(String repo, String branch) throws Exception {
        try (Repository r = new org.eclipse.jgit.storage.file.FileRepositoryBuilder().setGitDir(GIT_ROOT.resolve(repo).toFile())
                .setBare().build(); RevWalk walk = new RevWalk(r)) {
            var id = r.resolve("refs/heads/" + branch);
            return id == null ? null : walk.parseCommit(id).getFullMessage();
        }
    }

    @Test
    @Tag("FR-SCM-002") @Tag("FR-SCM-003") @Tag("FR-SCM-007") @Tag("FR-SCM-008") @Tag("FR-SCM-009") @Tag("FR-SCM-012")
    void gitHubAppInstallation(CapturedOutput output) throws Exception {
        String api = "/api/v3";
        String pem = GitHubAppJwtTest.pkcs1Pem(APP_KEY);
        API.stubFor(post(urlPathEqualTo(api + "/app/installations/42/access_tokens"))
                .withHeader("Authorization", matching("Bearer eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"))
                .withHeader("X-GitHub-Api-Version", equalTo("2026-03-10"))
                .withHeader("Accept", equalTo("application/vnd.github+json"))
                .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json").withBody(
                        "{\"token\":\"" + INSTALLATION_TOKEN + "\",\"expires_at\":\"" + Instant.now().plusSeconds(3600) + "\"}")));
        API.stubFor(post(urlPathEqualTo(api + "/app/installations/99/access_tokens"))
                .willReturn(aResponse().withStatus(401).withHeader("Content-Type", "application/json")
                        .withBody("{\"message\":\"A JSON web token could not be decoded\"}")));
        API.stubFor(get(urlPathEqualTo(api + "/installation/repositories"))
                .withHeader("Authorization", equalTo("Bearer " + INSTALLATION_TOKEN))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{\"total_count\":2,\"repositories\":["
                        + repoJson("acme/shop", GIT.url("acme/shop.git")) + ","
                        + repoJson("acme/evil", "https://evil.example.com/acme/evil.git") + "]}")));
        API.stubFor(get(urlPathEqualTo(api + "/repos/acme/shop")).withHeader("Authorization", equalTo("Bearer " + INSTALLATION_TOKEN))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(repoJson("acme/shop", GIT.url("acme/shop.git")))));
        API.stubFor(get(urlPathEqualTo(api + "/repos/acme/evil"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody(repoJson("acme/evil", "https://evil.example.com/acme/evil.git"))));
        API.stubFor(get(urlPathEqualTo(api + "/repos/acme/shop/branches"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        [{"name":"main","commit":{"sha":"1111111111111111111111111111111111111111"},"protected":true},
                         {"name":"develop","commit":{"sha":"2222222222222222222222222222222222222222"},"protected":false}]""")));
        API.stubFor(post(urlPathEqualTo(api + "/repos/acme/shop/pulls"))
                .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json")
                        .withBody("{\"number\":7,\"html_url\":\"https://github.example/acme/shop/pull/7\",\"state\":\"open\"}")));

        Setup s = setup("GITHUB");
        String repo = "/api/v1/projects/" + s.project() + "/repository";
        String base = "http://127.0.0.1:" + API.port();

        // A rejected credential is not stored.
        TestHttp.Response refused = s.o().put(repo + "/connection", Map.of("baseUrl", base, "authType", "GITHUB_APP",
                "appId", "123", "installationId", "99", "secret", pem));
        assertThat(refused.status()).as(refused.body()).isEqualTo(422);
        assertThat(refused.json().get("code").asString()).isEqualTo("INVALID_CREDENTIAL");
        assertThat(s.o().get(repo).json().get("connectionStatus").asString()).isEqualTo("UNVERIFIED");
        assertThat(s.d().put(repo + "/connection", Map.of("authType", "GITHUB_PAT", "secret", "x")).status())
                .as("only the owner configures").isEqualTo(403);

        TestHttp.Response connected = s.o().put(repo + "/connection", Map.of("baseUrl", base, "authType", "GITHUB_APP",
                "appId", "123", "installationId", "42", "secret", pem));
        assertThat(connected.status()).as(connected.body()).isEqualTo(200);
        assertThat(connected.json().get("repositories").toString()).contains("acme/shop").doesNotContain("acme/evil");
        for (String body : List.of(connected.body(), s.o().get(repo).body())) {
            assertThat(body).doesNotContain("PRIVATE KEY", pem.substring(40, 80), INSTALLATION_TOKEN);
        }
        assertThat(s.o().get(repo).json().get("credentialHint").asString()).isEqualTo("private key");
        String sealed = jdbc.sql("SELECT credential_sealed FROM scm_repositories WHERE project_id = :p").param("p", s.project())
                .query(String.class).single();
        assertThat(sealed).doesNotContain("PRIVATE KEY", pem.substring(40, 80));

        // FR-SCM-008: a repository whose clone URL points to another host is never cloned with the token.
        TestHttp.Response evil = s.o().put(repo, Map.of("repository", "acme/evil"));
        assertThat(evil.status()).isEqualTo(502);
        assertThat(evil.json().get("detail").asString()).contains("another host");

        assertThat(s.o().put(repo, Map.of("repository", "acme/shop")).status()).isEqualTo(200);
        JsonNode synced = awaitSync(s.o(), s.project());
        assertThat(synced.get("syncStatus").asString()).as(synced.toString()).isEqualTo("READY");
        assertThat(synced.get("currentBranch").asString()).isEqualTo("main");
        assertThat(s.d().get("/api/v1/projects/" + s.project() + "/files/content?path=src/App.java").json().get("content").asString())
                .isEqualTo("class App {}\n");
        assertThat(s.d().get(repo + "/branches").json().toString()).contains("\"name\":\"main\",\"sha\"", "\"protectedBranch\":true");

        // Agent work on a feature branch ends in a pull request that links requirements, task and evidence.
        assertThat(tool(s, "write_file", "{\"path\":\"src/Cart.java\",\"content\":\"class Cart {}\\n\"}").error()).isFalse();
        ToolProvider.Result commit = tool(s, "commit_changes", "{\"message\":\"Add cart\",\"branch\":\"aisep/cart\"}");
        assertThat(commit.error()).as(commit.content()).isFalse();
        ToolProvider.Result pr = tool(s, "open_pull_request", """
                {"branch":"aisep/cart","title":"Add cart","summary":"Adds the shopping cart.","requirementKeys":["FR-001","FR-002"],
                 "task":"T-3 Implement the cart","evidence":["Build run 12 passed"]}""");
        assertThat(pr.error()).as(pr.content()).isFalse();
        assertThat(pr.content()).contains("Opened #7", "https://github.example/acme/shop/pull/7");
        assertThat(commitMessage("acme/shop.git", "aisep/cart")).startsWith("Add cart\n\nAI-SEP-User: " + s.dev().id());
        List<LoggedRequest> pulls = API.findAll(postRequestedFor(urlPathEqualTo(api + "/repos/acme/shop/pulls")));
        assertThat(pulls).hasSize(1);
        API.verify(postRequestedFor(urlPathEqualTo(api + "/repos/acme/shop/pulls"))
                .withHeader("Authorization", equalTo("Bearer " + INSTALLATION_TOKEN))
                .withRequestBody(equalToJson("{\"title\":\"Add cart\",\"head\":\"aisep/cart\",\"base\":\"main\"}", true, true)));
        String prBody = new tools.jackson.databind.json.JsonMapper().readTree(pulls.getFirst().getBodyAsString()).get("body").asString();
        assertThat(prBody).contains("Adds the shopping cart.", "**Requirements:** FR-001, FR-002", "**Task:** T-3 Implement the cart",
                "Build run 12 passed", "Commit " + commit.content().substring("Committed ".length(), "Committed ".length() + 12));
        assertThat(s.d().get(repo + "/pull-requests").json().get(0).get("number").asInt()).isEqualTo(7);
        assertThat(GIT.seenUsers()).contains("x-access-token");

        // develop is not a feature branch: pushing it needs an authorization.
        TestHttp.Response develop = s.d().post(repo + "/push", Map.of("branch", "develop", "force", false));
        assertThat(develop.status()).isEqualTo(403);
        assertThat(develop.json().get("detail").asString()).contains("GIT_PUSH_PROTECTED for develop");

        // FR-SCM-008: neither the private key nor the token appear in logs.
        assertThat(output.getAll()).doesNotContain(INSTALLATION_TOKEN, pem.substring(40, 80));
    }

    @Test
    @Tag("FR-SCM-004") @Tag("FR-SCM-008") @Tag("FR-SCM-012")
    void gitLabProjectToken(CapturedOutput output) throws Exception {
        String api = "/api/v4";
        String project = "{\"id\":5,\"path_with_namespace\":\"acme/lab\",\"default_branch\":\"main\",\"http_url_to_repo\":\""
                + GIT.url("acme/lab.git") + "\",\"web_url\":\"https://gitlab.example/acme/lab\"}";
        API.stubFor(get(urlPathEqualTo(api + "/projects")).withHeader("PRIVATE-TOKEN", equalTo(GITLAB_TOKEN))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("[" + project + "]")));
        API.stubFor(get(urlPathEqualTo(api + "/projects")).withHeader("PRIVATE-TOKEN", equalTo("wrong"))
                .willReturn(aResponse().withStatus(401).withHeader("Content-Type", "application/json")
                        .withBody("{\"message\":\"401 Unauthorized\"}")));
        API.stubFor(get(urlPathMatching(api + "/projects/acme(%2F|/)lab")).withHeader("PRIVATE-TOKEN", equalTo(GITLAB_TOKEN))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(project)));
        API.stubFor(get(urlPathMatching(api + "/projects/acme(%2F|/)missing")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json").withBody(project.replace("acme/lab", "acme/missing"))));
        API.stubFor(get(urlPathMatching(api + "/projects/acme(%2F|/)lab/repository/branches"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(
                        "[{\"name\":\"main\",\"protected\":true,\"default\":true,\"commit\":{\"id\":\"abc\"}}]")));
        API.stubFor(post(urlPathMatching(api + "/projects/acme(%2F|/)lab/merge_requests"))
                .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json")
                        .withBody("{\"iid\":3,\"web_url\":\"https://gitlab.example/acme/lab/-/merge_requests/3\",\"state\":\"opened\"}")));

        Setup s = setup("GITLAB");
        String repo = "/api/v1/projects/" + s.project() + "/repository";
        String base = "http://127.0.0.1:" + API.port();
        assertThat(s.o().put(repo + "/connection", Map.of("baseUrl", base, "authType", "GITLAB_TOKEN", "secret", "wrong")).status())
                .isEqualTo(422);
        assertThat(s.o().put(repo + "/connection", Map.of("baseUrl", base, "authType", "GITHUB_PAT", "secret", "x")).status())
                .as("GitHub auth on a GitLab project").isEqualTo(422);
        TestHttp.Response connected = s.o().put(repo + "/connection", Map.of("baseUrl", base, "authType", "GITLAB_TOKEN",
                "secret", GITLAB_TOKEN));
        assertThat(connected.status()).as(connected.body()).isEqualTo(200);
        assertThat(connected.body()).contains("acme/lab").doesNotContain(GITLAB_TOKEN);
        assertThat(s.o().get(repo).json().get("credentialHint").asString()).isEqualTo("••••0002");
        // Re-saving without the secret keeps the stored one.
        assertThat(s.o().put(repo + "/connection", Map.of("baseUrl", base, "authType", "GITLAB_TOKEN")).status()).isEqualTo(200);

        assertThat(s.o().post(repo + "/validate", Map.of()).json().get("repositories").get(0).get("ref").asString()).isEqualTo("acme/lab");

        // A repository the Git server does not have: the sync job fails (after one retry) and says why.
        assertThat(s.o().put(repo, Map.of("repository", "acme/missing")).status()).isEqualTo(200);
        JsonNode failed = awaitSync(s.o(), s.project());
        assertThat(failed.get("syncStatus").asString()).isEqualTo("FAILED");
        assertThat(failed.get("syncError").asString()).contains("Git clone failed");
        assertThat(s.d().get("/api/v1/projects/" + s.project() + "/files").json().get("code").asString())
                .isEqualTo("WORKSPACE_NOT_READY");

        assertThat(s.o().put(repo, Map.of("repository", "acme/lab")).status()).isEqualTo(200);
        assertThat(awaitSync(s.o(), s.project()).get("syncStatus").asString()).isEqualTo("READY");
        assertThat(tool(s, "write_file", "{\"path\":\"NOTES.md\",\"content\":\"notes\\n\"}").error()).isFalse();
        assertThat(tool(s, "commit_changes", "{\"message\":\"Notes\",\"branch\":\"aisep/notes\"}").error()).isFalse();
        ToolProvider.Result mr = tool(s, "open_pull_request", "{\"branch\":\"aisep/notes\",\"title\":\"Notes\",\"requirementKeys\":[\"NFR-004\"]}");
        assertThat(mr.error()).as(mr.content()).isFalse();
        assertThat(mr.content()).contains("Opened #3");
        API.verify(postRequestedFor(urlPathMatching(api + "/projects/acme(%2F|/)lab/merge_requests"))
                .withHeader("PRIVATE-TOKEN", equalTo(GITLAB_TOKEN))
                .withRequestBody(equalToJson("{\"source_branch\":\"aisep/notes\",\"target_branch\":\"main\",\"title\":\"Notes\"}",
                        true, true)));
        assertThat(commitMessage("acme/lab.git", "aisep/notes")).startsWith("Notes\n\nAI-SEP-User: ");
        assertThat(GIT.seenUsers()).contains("oauth2");
        assertThat(s.d().post(repo + "/push", Map.of("branch", "main", "force", false)).json().get("code").asString())
                .isEqualTo("AUTHORIZATION_REQUIRED");
        assertThat(output.getAll()).doesNotContain(GITLAB_TOKEN);
    }
}
