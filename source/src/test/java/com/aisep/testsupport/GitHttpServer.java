package com.aisep.testsupport;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.Tomcat;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.http.server.GitServlet;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.ReceivePack;
import org.eclipse.jgit.transport.UploadPack;

/**
 * A smart-HTTP Git server (JGit's GitServlet in an embedded Tomcat on 127.0.0.1) standing in for
 * GitHub/GitLab Git hosting. It requires HTTP Basic credentials from an allowed set and records
 * the user names it saw, so tests can prove which credential the client sent.
 */
public final class GitHttpServer implements AutoCloseable {

    private final Tomcat tomcat;
    private final Path base;
    private final int port;
    private final List<String> seenUsers = new CopyOnWriteArrayList<>();

    private GitHttpServer(Path base, Set<Map.Entry<String, String>> credentials) throws LifecycleException {
        this.base = base;
        GitServlet git = new GitServlet();
        git.setRepositoryResolver((req, name) -> {
            Path dir = base.resolve(name).normalize();
            if (!dir.startsWith(base) || !Files.isDirectory(dir)) {
                throw new org.eclipse.jgit.errors.RepositoryNotFoundException(name);
            }
            try {
                return new FileRepositoryBuilder().setGitDir(dir.toFile()).setBare().build();
            } catch (IOException e) {
                throw new org.eclipse.jgit.errors.RepositoryNotFoundException(name, e);
            }
        });
        git.setUploadPackFactory((req, db) -> new UploadPack(db));
        git.setReceivePackFactory((req, db) -> new ReceivePack(db));
        HttpServlet guarded = new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            public void init(ServletConfig config) throws ServletException {
                super.init(config);
                git.init(config);
            }

            @Override
            protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
                String auth = req.getHeader("Authorization");
                if (auth != null && auth.startsWith("Basic ")) {
                    String[] pair = new String(Base64.getDecoder().decode(auth.substring(6)), StandardCharsets.UTF_8).split(":", 2);
                    if (pair.length == 2 && credentials.contains(Map.entry(pair[0], pair[1]))) {
                        seenUsers.add(pair[0]);
                        git.service(req, resp);
                        return;
                    }
                }
                resp.setHeader("WWW-Authenticate", "Basic realm=\"git\"");
                resp.sendError(401);
            }
        };
        tomcat = new Tomcat();
        tomcat.setBaseDir(base.resolve(".tomcat").toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        Context ctx = tomcat.addContext("", base.toString());
        Tomcat.addServlet(ctx, "git", guarded);
        ctx.addServletMappingDecoded("/*", "git");
        tomcat.start();
        port = tomcat.getConnector().getLocalPort();
    }

    public static GitHttpServer start(Path base, Set<Map.Entry<String, String>> credentials) {
        try {
            return new GitHttpServer(base, credentials);
        } catch (LifecycleException e) {
            throw new IllegalStateException(e);
        }
    }

    public String url(String repo) {
        return "http://127.0.0.1:" + port + "/" + repo;
    }

    public List<String> seenUsers() {
        return seenUsers;
    }

    /** Creates a bare repository {@code name} with one commit on main holding {@code files}. */
    public Repository createRepository(String name, Map<String, String> files) {
        try {
            Path work = Files.createTempDirectory("git-seed-");
            try (Git seed = Git.init().setDirectory(work.toFile()).setInitialBranch("main").call()) {
                for (Map.Entry<String, String> f : files.entrySet()) {
                    Path p = work.resolve(f.getKey());
                    Files.createDirectories(p.getParent());
                    Files.writeString(p, f.getValue());
                }
                seed.add().addFilepattern(".").call();
                seed.commit().setMessage("Initial").setSign(false).setAuthor("seed", "seed@test").setCommitter("seed", "seed@test")
                        .call();
                seed.branchCreate().setName("develop").call();
            }
            Path bare = base.resolve(name);
            Git.cloneRepository().setURI(work.toUri().toString()).setDirectory(bare.toFile()).setBare(true)
                    .setCloneAllBranches(true).call().close();
            Repository repo = new FileRepositoryBuilder().setGitDir(bare.toFile()).setBare().build();
            try (Git g = new Git(repo)) {
                // Bring the develop branch from the seed's remote-tracking ref.
                for (var ref : repo.getRefDatabase().getRefs()) {
                    if (ref.getName().startsWith("refs/remotes/origin/")) {
                        String branch = ref.getName().substring("refs/remotes/origin/".length());
                        if (!branch.equals("HEAD") && repo.findRef("refs/heads/" + branch) == null) {
                            g.branchCreate().setName(branch).setStartPoint(ref.getName()).call();
                        }
                    }
                }
            }
            return repo;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        try {
            tomcat.stop();
            tomcat.destroy();
        } catch (LifecycleException e) {
            throw new IllegalStateException(e);
        }
    }
}
