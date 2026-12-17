package com.aisep.scm;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.ContentScope;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.execution.api.WorkspaceInput;
import com.aisep.execution.spi.WorkspaceSource;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectDeleted;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.scm.application.RepositoryService;
import com.aisep.scm.infrastructure.ScmPaths;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.NullProgressMonitor;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.BundleWriter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Local Git mode end to end over HTTP (FR-SCM-005, -006, -010, -011, -013, -014, -015): import,
 * browsing, export, agent file tools and commits, pushes with and without authorizations, branch
 * deletion, repository archives, the sandbox snapshot and clean-up after deletion.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class LocalRepositoryIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("scmlocal");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired Capabilities capabilities;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired OptInService optIns;
    @Autowired RepositoryService repositories;
    @Autowired List<ToolProvider> toolProviders;
    @Autowired WorkspaceSource workspaceSource;
    @Autowired ScmPaths paths;
    @Autowired JdbcClient jdbc;
    @Autowired ApplicationEventPublisher events;
    @Autowired TransactionTemplate tx;
    @TempDir Path tmp;

    private record Setup(UserSummary admin, UserSummary owner, UserSummary dev, UUID project, TestHttp o, TestHttp d) {}

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private Setup setup(boolean inProgress) {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        TestHttp o = login(owner);
        UUID project = UUID.fromString(o.post("/api/v1/projects", Map.of("name", "Shop " + UUID.randomUUID().toString().substring(0, 4),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", dev.id().toString(), "role", "CONTRIBUTOR"));
        int disclosure = optIns.currentDisclosure().version();
        UUID optIn = optIns.request(owner.id(), project, ContentScope.SOURCE_CODE, disclosure).optInId();
        optIns.approve(admin.id(), optIn, disclosure, null);
        if (inProgress) {
            toInProgress(project);
        }
        return new Setup(admin, owner, dev, project, o, login(dev));
    }

    private void toInProgress(UUID project) {
        lifecycle.transition(project, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "t");
        lifecycle.transition(project, ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING, null, "t");
        lifecycle.transition(project, ProjectState.BASELINE_PENDING, ProjectState.BASELINED, null, "t");
        lifecycle.transition(project, ProjectState.BASELINED, ProjectState.IN_PROGRESS, null, "t");
    }

    private ToolProvider scmTools() {
        return toolProviders.stream().filter(p -> p.tools().stream().anyMatch(t -> t.key().equals("write_file"))).findFirst()
                .orElseThrow();
    }

    private ToolProvider.Result tool(Setup s, UserSummary user, String key, String inputJson) {
        return scmTools().execute(new ToolProvider.Invocation(UUID.randomUUID(), UUID.randomUUID(), s.project(), user.id(),
                "DEVELOPER", key, inputJson));
    }

    private static Map<String, String> unzip(byte[] zip) throws Exception {
        Map<String, String> out = new HashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                out.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private void authorize(Setup s, String operation, String target) {
        TestHttp.Response r = s.d().post("/api/v1/projects/" + s.project() + "/destructive-authorizations",
                Map.of("operation", operation, "target", target, "reason", "Needed for the test"));
        assertThat(r.status()).as(r.body()).isEqualTo(201);
        TestHttp.Response a = s.o().post("/api/v1/destructive-authorizations/" + r.json().get("id").asString() + "/approve", Map.of());
        assertThat(a.status()).as(a.body()).isEqualTo(200);
    }

    @Test
    @Tag("FR-SCM-005") @Tag("FR-SCM-006") @Tag("FR-SCM-013")
    void zipImportBrowseAndExport() throws Exception {
        Setup s = setup(false);
        String repo = "/api/v1/projects/" + s.project() + "/repository";
        JsonNode before = s.o().get(repo).json();
        assertThat(before.get("provider").asString()).isEqualTo("LOCAL");
        assertThat(before.get("configured").asBoolean()).isFalse();

        byte[] zip = new ZipFixtures().file("shop-1.0/README.md", "# Shop\n").file("shop-1.0/src/App.java", "class App {}\n")
                .file("shop-1.0/.gitignore", "build/\n").bytes();
        TestHttp.Response imported = s.d().postBytes(repo + "/import?kind=ZIP&name=shop-1.0.zip", zip, "application/octet-stream");
        assertThat(imported.status()).as(imported.body()).isEqualTo(201);
        assertThat(imported.json().get("branch").asString()).isEqualTo("main");
        assertThat(imported.json().get("files").asInt()).isEqualTo(3);
        String sha = imported.json().get("commitSha").asString();

        JsonNode view = s.o().get(repo).json();
        assertThat(view.get("syncStatus").asString()).isEqualTo("READY");
        assertThat(view.get("headSha").asString()).isEqualTo(sha);
        assertThat(view.get("currentBranch").asString()).isEqualTo("main");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files").json().get("entries").toString())
                .contains("\"name\":\"src\"", "\"name\":\"README.md\"");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files/content?path=src/App.java").json().get("content").asString())
                .isEqualTo("class App {}\n");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files/content?path=README.md&ref=main").json().get("content").asString())
                .isEqualTo("# Shop\n");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files/content?path=../../etc/passwd").status()).isEqualTo(422);
        // Browsing a committed tree by branch.
        JsonNode atMain = s.o().get("/api/v1/projects/" + s.project() + "/files?ref=main&path=src").json();
        assertThat(atMain.get("commit").asString()).isEqualTo(sha);
        assertThat(atMain.get("entries").get(0).get("path").asString()).isEqualTo("src/App.java");
        assertThat(atMain.get("entries").get(0).get("size").asLong()).isEqualTo(13);
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files?ref=main").json().get("entries").get(0).get("name").asString())
                .as("folders first").isEqualTo("src");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files?ref=main&path=README.md").json().get("code").asString())
                .isEqualTo("NOT_A_FOLDER");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files?ref=nope").json().get("code").asString()).isEqualTo("UNKNOWN_REF");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files/content?path=missing.txt&ref=main").json().get("code").asString())
                .isEqualTo("NOT_FOUND_FILE");
        assertThat(s.o().get("/api/v1/projects/" + s.project() + "/files/content?path=src&ref=main").json().get("code").asString())
                .isEqualTo("NOT_FOUND_FILE");
        assertThat(s.o().get(repo + "/status").json().get("changes").size()).isZero();
        JsonNode commits = s.o().get(repo + "/commits").json();
        assertThat(commits.get(0).get("sha").asString()).isEqualTo(sha);
        assertThat(commits.get(0).get("message").asString()).startsWith("Import shop-1.0.zip")
                .contains("AI-SEP-User: " + s.dev().id(), "AI-SEP-Project: " + s.project());
        assertThat(commits.get(0).get("authorName").asString()).isEqualTo("AI-SEP");
        assertThat(unzip(s.o().download(repo + "/archive"))).containsEntry("src/App.java", "class App {}\n").hasSize(3);
        assertThat(s.o().get(repo + "/branches").json().toString()).contains("\"name\":\"main\"", "\"defaultBranch\":true");

        // A hostile archive is refused, changes nothing and is recorded.
        TestHttp.Response evil = s.d().postBytes(repo + "/import?kind=ZIP&name=evil.zip",
                new ZipFixtures().file("../../evil.sh", "rm -rf /").bytes(), "application/octet-stream");
        assertThat(evil.status()).isEqualTo(422);
        assertThat(evil.json().get("code").asString()).isEqualTo("UNSAFE_PATH");
        assertThat(s.o().get(repo + "/commits").json().size()).isEqualTo(1);
        JsonNode ops = s.o().get(repo + "/operations").json();
        assertThat(ops.get(0).get("operation").asString()).isEqualTo("SCM_IMPORT");
        assertThat(ops.get(0).get("result").asString()).isEqualTo("FAILURE");
        assertThat(ops.get(1).get("commitSha").asString()).isEqualTo(sha);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE project_id = :p AND event_type = 'SCM_IMPORT' AND CAST(target_json AS jsonb)->>'commitSha' = :sha")
                .param("p", s.project()).param("sha", sha).query(Integer.class).single()).isEqualTo(1);

        // Viewers read but may not import; outsiders see nothing.
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        s.o().post("/api/v1/projects/" + s.project() + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));
        TestHttp v = login(viewer);
        assertThat(v.get("/api/v1/projects/" + s.project() + "/files/content?path=README.md").status()).isEqualTo(200);
        assertThat(v.postBytes(repo + "/import?kind=ZIP&name=x.zip", zip, "application/octet-stream").status()).isEqualTo(403);
        assertThat(s.o().postBytes(repo + "/import?kind=ZIP&name=x.zip", zip, "application/octet-stream").status())
                .as("the owner lacks the DEVELOPER capability").isEqualTo(403);
        TestHttp outsider = login(newUser(accounts, Role.USER, false, false));
        assertThat(outsider.get(repo).status()).isEqualTo(404);
        assertThat(outsider.get("/api/v1/projects/" + s.project() + "/files").status()).isEqualTo(404);
    }

    @Test
    @Tag("FR-SCM-010") @Tag("FR-SCM-011") @Tag("FR-SCM-014") @Tag("FR-SCM-015")
    void agentToolsCommitOnFeatureBranchesAndPushesNeedAuthorizations() throws Exception {
        Setup s = setup(true);
        String repo = "/api/v1/projects/" + s.project() + "/repository";
        s.d().postBytes(repo + "/import?kind=ZIP&name=app.zip", new ZipFixtures().file("App.java", "class App {}\n").bytes(),
                "application/octet-stream");

        assertThat(tool(s, s.dev(), "list_files", "{}").content()).contains("App.java");
        ToolProvider.Result read = tool(s, s.dev(), "read_file", "{\"path\":\"App.java\"}");
        assertThat(read.untrusted()).isTrue();
        assertThat(read.contentScopes()).containsExactly(ContentScope.SOURCE_CODE);
        assertThat(read.content()).contains("class App {}");
        assertThat(tool(s, s.dev(), "read_file", "{\"path\":\"../../../etc/passwd\"}").error()).isTrue();
        assertThat(tool(s, s.dev(), "write_file", "{\"path\":\"src/Login.java\",\"content\":\"class Login {}\\n\"}").error()).isFalse();
        assertThat(tool(s, s.dev(), "edit_file", "{\"path\":\"App.java\",\"oldText\":\"App {}\",\"newText\":\"App { Login l; }\"}")
                .error()).isFalse();
        assertThat(tool(s, s.dev(), "search_files", "{\"query\":\"Login\"}").content()).contains("App.java:1:", "src/Login.java:1:");
        assertThat(s.d().get(repo + "/status").json().get("changes").toString()).contains("src/Login.java", "App.java");

        // Branches created over REST follow the convention too.
        assertThat(s.d().post(repo + "/branches", Map.of("name", "feature/x")).json().get("code").asString())
                .isEqualTo("NOT_A_FEATURE_BRANCH");
        assertThat(s.d().post(repo + "/branches", Map.of("name", "a..b")).json().get("code").asString()).isEqualTo("INVALID_BRANCH");
        assertThat(s.d().post(repo + "/branches", Map.of("name", "aisep/spike", "from", "main")).status()).isEqualTo(201);
        assertThat(s.d().get(repo).json().get("currentBranch").asString()).isEqualTo("aisep/spike");
        assertThat(s.d().get(repo + "/branches").json().toString()).contains("\"name\":\"aisep/spike\"", "\"current\":true");
        assertThat(s.o().post(repo + "/branches", Map.of("name", "aisep/o")).status()).as("owner without DEVELOPER").isEqualTo(403);

        // FR-SCM-010: commits only on feature branches.
        ToolProvider.Result onMain = tool(s, s.dev(), "commit_changes", "{\"message\":\"x\",\"branch\":\"main\"}");
        assertThat(onMain.error()).isTrue();
        assertThat(onMain.content()).contains("feature branch");
        ToolProvider.Result commit = tool(s, s.dev(), "commit_changes",
                "{\"message\":\"Add login\\n\\nAI-SEP-User: forged\",\"branch\":\"aisep/login\"}");
        assertThat(commit.error()).as(commit.content()).isFalse();
        JsonNode head = s.d().get(repo + "/commits?ref=aisep/login").json().get(0);
        assertThat(head.get("message").asString()).isEqualTo("Add login\n\nAI-SEP-User: " + s.dev().id() + "\nAI-SEP-Project: "
                + s.project() + "\nAI-SEP-Job: " + head.get("message").asString().replaceAll("(?s).*AI-SEP-Job: ", "").trim() + "\n");
        assertThat(head.get("authorEmail").asString()).isEqualTo("ai-sep@localhost");
        assertThat(tool(s, s.dev(), "commit_changes", "{\"message\":\"again\",\"branch\":\"aisep/login\"}").content())
                .contains("no changes");

        // FR-SCM-015: without the DEVELOPER capability, writes and commits are refused server-side.
        UserSummary contributor = newUser(accounts, Role.USER, false, false);
        s.o().post("/api/v1/projects/" + s.project() + "/members", Map.of("userId", contributor.id().toString(), "role", "CONTRIBUTOR"));
        assertThatThrownBy(() -> repositories.writableFiles(contributor.id(), s.project())).isInstanceOf(AccessDenied.class);
        assertThatThrownBy(() -> repositories.commit(contributor.id(), s.project(), null, "x", "aisep/y")).isInstanceOf(AccessDenied.class);
        assertThat(tool(s, contributor, "write_file", "{\"path\":\"x\",\"content\":\"y\"}").content()).contains("Not done");

        // A feature branch pushes without authorization; the local "pull request" is the pushed branch.
        ToolProvider.Result pr = tool(s, s.dev(), "open_pull_request",
                "{\"branch\":\"aisep/login\",\"title\":\"Login\",\"requirementKeys\":[\"FR-001\"]}");
        assertThat(pr.error()).as(pr.content()).isFalse();
        assertThat(pr.content()).contains("aisep/login is in the local repository", "no pull requests");
        try (Repository bare = new FileRepositoryBuilder().setGitDir(paths.bareRepository(s.project()).toFile()).build()) {
            assertThat(bare.resolve("refs/heads/aisep/login")).isNotNull();
        }

        // FR-SCM-010: the default branch needs a GIT_PUSH_PROTECTED authorization, used once.
        TestHttp.Response denied = s.d().post(repo + "/push", Map.of("branch", "main", "force", false));
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.json().get("code").asString()).isEqualTo("AUTHORIZATION_REQUIRED");
        assertThat(denied.json().get("detail").asString()).contains("GIT_PUSH_PROTECTED for main");
        authorize(s, "GIT_PUSH_PROTECTED", "main");
        TestHttp.Response pushed = s.d().post(repo + "/push", Map.of("branch", "main", "force", false));
        assertThat(pushed.status()).as(pushed.body()).isEqualTo(200);
        assertThat(s.d().post(repo + "/push", Map.of("branch", "main", "force", false)).status()).as("single use").isEqualTo(403);

        // FR-SCM-011: rewriting a pushed branch is rejected; a force push needs its own authorization.
        Path ws = paths.workspace(s.project());
        try (Git git = Git.open(ws.toFile())) {
            git.checkout().setName("aisep/login").call();
            Files.writeString(ws.resolve("App.java"), "class App { rewritten }\n");
            git.add().addFilepattern(".").call();
            git.commit().setAmend(true).setMessage("rewritten").setSign(false).setAuthor("t", "t@t").setCommitter("t", "t@t").call();
        }
        TestHttp.Response rejected = s.d().post(repo + "/push", Map.of("branch", "aisep/login", "force", false));
        assertThat(rejected.status()).isEqualTo(409);
        assertThat(rejected.json().get("detail").asString()).contains("REJECTED_NONFASTFORWARD", "force push");
        assertThat(s.d().post(repo + "/push", Map.of("branch", "aisep/login", "force", true)).status()).isEqualTo(403);
        authorize(s, "GIT_FORCE_PUSH", "aisep/login");
        assertThat(s.d().post(repo + "/push", Map.of("branch", "aisep/login", "force", true)).status()).isEqualTo(200);

        // FR-SCM-011: deleting a branch needs a GIT_BRANCH_DELETE authorization for that branch.
        try (Git git = Git.open(ws.toFile())) {
            git.checkout().setName("main").call();
        }
        assertThat(s.d().delete(repo + "/branches?name=aisep/login", null).status()).isEqualTo(403);
        authorize(s, "GIT_BRANCH_DELETE", "aisep/login");
        assertThat(s.d().delete(repo + "/branches?name=aisep/login", null).status()).isEqualTo(204);
        try (Repository bare = new FileRepositoryBuilder().setGitDir(paths.bareRepository(s.project()).toFile()).build()) {
            assertThat(bare.resolve("refs/heads/aisep/login")).isNull();
        }
        List<String> audited = jdbc.sql("SELECT event_type || ':' || outcome FROM audit_log WHERE project_id = :p AND event_type LIKE 'SCM_%' ORDER BY seq")
                .param("p", s.project()).query(String.class).list();
        assertThat(audited).contains("SCM_COMMIT:SUCCESS", "SCM_PUSH:SUCCESS", "SCM_PUSH:DENIED", "SCM_PUSH:FAILURE",
                "SCM_FORCE_PUSH:SUCCESS", "SCM_BRANCH_DELETE:SUCCESS");
    }

    @Test
    @Tag("FR-SCM-005")
    void repositoryArchivesBringBranchesAndHistory() throws Exception {
        Setup s = setup(false);
        String repo = "/api/v1/projects/" + s.project() + "/repository";
        Path src = tmp.resolve("src");
        try (Git git = Git.init().setDirectory(src.toFile()).setInitialBranch("main").call()) {
            Files.writeString(src.resolve("a.txt"), "a");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("first").setSign(false).setAuthor("t", "t@t").setCommitter("t", "t@t").call();
            git.branchCreate().setName("develop").call();
            git.checkout().setName("develop").call();
            Files.writeString(src.resolve("b.txt"), "b");
            git.add().addFilepattern(".").call();
            RevCommit second = git.commit().setMessage("second").setSign(false).setAuthor("t", "t@t").setCommitter("t", "t@t").call();
            BundleWriter bundle = new BundleWriter(git.getRepository());
            for (String b : List.of("main", "develop")) {
                bundle.include(git.getRepository().findRef(Constants.R_HEADS + b));
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bundle.writeBundle(NullProgressMonitor.INSTANCE, out);
            TestHttp.Response imported = s.d().postBytes(repo + "/import?kind=ARCHIVE&name=shop.bundle", out.toByteArray(),
                    "application/octet-stream");
            assertThat(imported.status()).as(imported.body()).isEqualTo(201);
            assertThat(imported.json().get("branch").asString()).isEqualTo("main");
            assertThat(s.o().get(repo + "/commits?ref=develop").json().get(0).get("sha").asString()).isEqualTo(second.name());
        }
        assertThat(s.o().get(repo + "/branches").json().toString()).contains("\"name\":\"develop\"");

        // A zipped repository works too; one with links does not.
        Setup s2 = setup(false);
        String repo2 = "/api/v1/projects/" + s2.project() + "/repository";
        TestHttp.Response zipped = s2.d().postBytes(repo2 + "/import?kind=ARCHIVE&name=repo.zip", ZipFixtures.ofFolder(src, "shop/"),
                "application/octet-stream");
        assertThat(zipped.status()).as(zipped.body()).isEqualTo(201);
        TestHttp.Response content2 = s2.o().get("/api/v1/projects/" + s2.project() + "/files/content?path=a.txt&ref=main");
        assertThat(content2.status()).as(content2.body()).isEqualTo(200);
        assertThat(content2.json().get("content").asString()).isEqualTo("a");
        TestHttp.Response linked = s2.d().postBytes(repo2 + "/import?kind=ARCHIVE&name=bad.zip",
                new ZipFixtures().file("r/.git/HEAD", "x").symlink("r/.git/objects", "/etc").bytes(), "application/octet-stream");
        assertThat(linked.status()).isEqualTo(422);
        assertThat(linked.json().get("code").asString()).isEqualTo("UNSAFE_SYMLINK");
    }

    @Test
    @Tag("FR-EXE-008")
    void sandboxSnapshotExcludesGitIgnoredFilesAndIsRemovedWithTheProject() throws Exception {
        Setup s = setup(false);
        String repo = "/api/v1/projects/" + s.project() + "/repository";
        s.d().postBytes(repo + "/import?kind=ZIP&name=app.zip", new ZipFixtures().file("App.java", "class App {}\n")
                .file(".gitignore", "build/\n").bytes(), "application/octet-stream");
        Path ws = paths.workspace(s.project());
        Files.createDirectories(ws.resolve("build"));
        Files.writeString(ws.resolve("build/out.class"), "binary");
        WorkspaceInput input = workspaceSource.workspace(s.project()).orElseThrow();
        List<String> files = new ArrayList<>();
        input.visit((path, size, executable, content) -> files.add(path));
        assertThat(files).containsExactlyInAnyOrder("App.java", ".gitignore");

        tx.executeWithoutResult(t -> events.publishEvent(new ProjectDeleted(s.project(), "X")));
        await().atMost(Duration.ofSeconds(10)).until(() -> !Files.exists(ws) && !Files.exists(paths.bareRepository(s.project())));
    }
}
