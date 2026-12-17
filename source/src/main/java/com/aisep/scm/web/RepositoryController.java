package com.aisep.scm.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.identity.api.CurrentUser;
import com.aisep.platform.api.RateLimits;
import com.aisep.scm.application.GitTrees;
import com.aisep.scm.application.RepositoryService.BranchView;
import com.aisep.scm.application.RepositoryService.ImportKind;
import com.aisep.scm.application.RepositoryService.Imported;
import com.aisep.scm.application.RepositoryService.RepositoryView;
import com.aisep.scm.application.RepositoryService.WorkspaceStatus;
import com.aisep.scm.application.RepositoryService;
import com.aisep.scm.application.SourceControlProvider.CommitInfo;
import com.aisep.scm.application.SourceControlProvider.PushOutcome;
import com.aisep.scm.application.SourceControlProvider.RemoteRepository;
import com.aisep.scm.infrastructure.JdbcScmStore.OperationRow;
import com.aisep.scm.infrastructure.JdbcScmStore.PullRequestRow;
import com.aisep.scm.infrastructure.ScmProperties;
import com.aisep.scm.infrastructure.WorkspaceFileSystem;
import com.aisep.shared.Errors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Source control API (SDD 13.2 "Source control"). Credentials go in, never out (FR-SCM-008). */
@RestController
class RepositoryController {

    /** The secret is write-only: it is accepted here and never part of any response. */
    record ConnectionRequest(@Nullable @Size(max = 500) String baseUrl, @NotBlank @Size(max = 64) String authType,
            @Nullable @Size(max = 50) String appId, @Nullable @Size(max = 30) String installationId,
            @Nullable @Size(max = 20_000) String secret) {

        @Override
        public String toString() {
            return "ConnectionRequest[" + baseUrl + ", " + authType + "]";
        }
    }

    record RepositoryOption(String ref, String name, @Nullable String webUrl, String defaultBranch) {}

    record RepositoryChoice(@NotBlank @Size(max = 300) String repository) {}

    record BranchRequest(@NotBlank @Size(max = 200) String name, @Nullable @Size(max = 200) String from) {}

    record PushRequest(@NotBlank @Size(max = 200) String branch, boolean force) {}

    record FileListing(@Nullable String ref, @Nullable String commit, String path, List<FileEntry> entries) {}

    record FileEntry(String path, String name, boolean directory, long size) {}

    record FileContent(String path, @Nullable String ref, String content) {}

    private final RepositoryService repositories;
    private final ScmProperties properties;
    private final RateLimits rateLimits;

    RepositoryController(RepositoryService repositories, ScmProperties properties, RateLimits rateLimits) {
        this.rateLimits = rateLimits;
        this.repositories = repositories;
        this.properties = properties;
    }

    private static UUID actor() {
        return CurrentUser.require().userId();
    }

    private static List<RepositoryOption> options(List<RemoteRepository> repos) {
        return repos.stream().map(r -> new RepositoryOption(r.ref(), r.name(), r.webUrl(), r.defaultBranch())).toList();
    }

    @GetMapping("/api/v1/projects/{id}/repository")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    RepositoryView repository(@PathVariable UUID id) {
        return repositories.view(id);
    }

    @PutMapping("/api/v1/projects/{id}/repository/connection")
    @RequiresAccess(value = Operation.REPO_CONFIGURE, projectIdParam = "id")
    Map<String, Object> connect(@PathVariable UUID id, @Valid @RequestBody ConnectionRequest body) {
        List<RemoteRepository> repos = repositories.configureConnection(actor(), id, body.baseUrl(), body.authType(),
                body.appId(), body.installationId(), body.secret());
        return Map.of("repositories", options(repos), "repository", repositories.view(id));
    }

    @PostMapping("/api/v1/projects/{id}/repository/validate")
    @RequiresAccess(value = Operation.REPO_CONFIGURE, projectIdParam = "id")
    Map<String, Object> validate(@PathVariable UUID id) {
        return Map.of("repositories", options(repositories.revalidate(actor(), id)), "repository", repositories.view(id));
    }

    @PutMapping("/api/v1/projects/{id}/repository")
    @RequiresAccess(value = Operation.REPO_CONFIGURE, projectIdParam = "id")
    RepositoryView link(@PathVariable UUID id, @Valid @RequestBody RepositoryChoice body) {
        return repositories.linkRepository(actor(), id, body.repository());
    }

    @PostMapping("/api/v1/projects/{id}/repository/sync")
    @RequiresAccess(value = Operation.REPO_CONFIGURE, projectIdParam = "id")
    ResponseEntity<RepositoryView> sync(@PathVariable UUID id) {
        repositories.requestSync(actor(), id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(repositories.view(id));
    }

    /** Raw upload (application/octet-stream) so the repository limit applies instead of the document limit. */
    @PostMapping(value = "/api/v1/projects/{id}/repository/import", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @RequiresAccess(value = Operation.REPO_IMPORT, projectIdParam = "id")
    ResponseEntity<Imported> importArchive(@PathVariable UUID id, @RequestParam ImportKind kind,
            @RequestParam @Size(max = 255) String name, HttpServletRequest request) {
        rateLimits.acquire(RateLimits.Category.UPLOAD, actor().toString());
        long max = properties.maxUploadSize().toBytes();
        if (request.getContentLengthLong() > max) {
            throw new Errors.PayloadTooLarge("Uploads are limited to " + properties.maxUploadSize() + ".");
        }
        Path upload = null;
        try {
            upload = Files.createTempFile("aisep-upload-", ".bin");
            try (InputStream in = request.getInputStream(); OutputStream out = Files.newOutputStream(upload)) {
                byte[] buf = new byte[64 * 1024];
                long total = 0;
                int r;
                while ((r = in.read(buf)) > 0) {
                    total += r;
                    if (total > max) {
                        throw new Errors.PayloadTooLarge("Uploads are limited to " + properties.maxUploadSize() + ".");
                    }
                    out.write(buf, 0, r);
                }
                if (total == 0) {
                    throw new Errors.BadRequest("EMPTY_UPLOAD", "The upload is empty.");
                }
            }
            Imported result = repositories.importArchive(actor(), id, kind, upload,
                    name.replaceAll("[^A-Za-z0-9._ -]", "_"));
            return ResponseEntity.status(HttpStatus.CREATED).body(result);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (upload != null) {
                try {
                    Files.deleteIfExists(upload);
                } catch (IOException ignored) {
                    // temporary file
                }
            }
        }
    }

    @GetMapping("/api/v1/projects/{id}/repository/branches")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    List<BranchView> branches(@PathVariable UUID id) {
        return repositories.branches(id);
    }

    @PostMapping("/api/v1/projects/{id}/repository/branches")
    @RequiresAccess(value = Operation.GIT_COMMIT, projectIdParam = "id")
    ResponseEntity<Map<String, String>> createBranch(@PathVariable UUID id, @Valid @RequestBody BranchRequest body) {
        String name = repositories.createBranch(actor(), id, null, body.name(), body.from());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("name", name));
    }

    @DeleteMapping("/api/v1/projects/{id}/repository/branches")
    // The endpoint checks the base rights; the service checks GIT_BRANCH_DELETE for this branch and
    // uses up its authorization (the destructive target is the branch, not known to the interceptor).
    @RequiresAccess(value = Operation.GIT_COMMIT, projectIdParam = "id")
    ResponseEntity<Void> deleteBranch(@PathVariable UUID id, @RequestParam String name) {
        repositories.deleteBranch(actor(), id, name);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/v1/projects/{id}/repository/push")
    @RequiresAccess(value = Operation.GIT_PUSH_FEATURE, projectIdParam = "id")
    PushOutcome push(@PathVariable UUID id, @Valid @RequestBody PushRequest body) {
        // The push decides which operations apply (feature, protected, force) and checks each one.
        return repositories.push(actor(), id, null, body.branch(), body.force());
    }

    @GetMapping("/api/v1/projects/{id}/repository/commits")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    List<CommitInfo> commits(@PathVariable UUID id, @RequestParam(required = false) String ref,
            @RequestParam(defaultValue = "50") int limit) {
        return repositories.commits(actor(), id, ref, Math.max(1, Math.min(limit, 200)));
    }

    @GetMapping("/api/v1/projects/{id}/repository/status")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    WorkspaceStatus status(@PathVariable UUID id) {
        return repositories.status(actor(), id);
    }

    @GetMapping("/api/v1/projects/{id}/repository/pull-requests")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    List<PullRequestRow> pullRequests(@PathVariable UUID id) {
        return repositories.pullRequests(id);
    }

    @GetMapping("/api/v1/projects/{id}/repository/operations")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    List<OperationRow> operations(@PathVariable UUID id) {
        return repositories.operations(id);
    }

    @GetMapping("/api/v1/projects/{id}/repository/archive")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    ResponseEntity<InputStreamResource> archive(@PathVariable UUID id, @RequestParam(required = false) String ref) {
        try {
            Path zip = Files.createTempFile("aisep-archive-", ".zip");
            try (OutputStream out = Files.newOutputStream(zip)) {
                repositories.exportArchive(actor(), id, ref, out);
            } catch (RuntimeException e) {
                Files.deleteIfExists(zip);
                throw e;
            }
            long size = Files.size(zip);
            InputStream in = new java.io.FilterInputStream(Files.newInputStream(zip)) {
                @Override
                public void close() throws IOException {
                    super.close();
                    Files.deleteIfExists(zip);
                }
            };
            String fileName = "source-" + (ref == null || ref.isBlank() ? "default" : ref.replaceAll("[^A-Za-z0-9._-]", "-")) + ".zip";
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip")).contentLength(size)
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
                    .header("X-Content-Type-Options", "nosniff").body(new InputStreamResource(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @GetMapping("/api/v1/projects/{id}/files")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    FileListing files(@PathVariable UUID id, @RequestParam(defaultValue = "") String path,
            @RequestParam(required = false) String ref) {
        if (ref != null && !ref.isBlank()) {
            GitTrees.TreeListing listing = repositories.listAt(actor(), id, ref, path);
            return new FileListing(listing.ref(), listing.commit(), path,
                    listing.entries().stream().map(e -> new FileEntry(e.path(), name(e.path()), e.directory(), e.size()))
                            .sorted(FILE_ORDER).toList());
        }
        List<WorkspaceFileSystem.Entry> entries = repositories.files(actor(), id).list(path, false, 2000);
        return new FileListing(null, null, path, entries.stream()
                .map(e -> new FileEntry(e.path(), name(e.path()), e.directory(), e.size())).sorted(FILE_ORDER).toList());
    }

    private static final java.util.Comparator<FileEntry> FILE_ORDER = java.util.Comparator
            .comparing((FileEntry e) -> !e.directory()).thenComparing(FileEntry::name, String.CASE_INSENSITIVE_ORDER);

    private static String name(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    @GetMapping("/api/v1/projects/{id}/files/content")
    @RequiresAccess(value = Operation.SOURCE_READ, projectIdParam = "id")
    FileContent content(@PathVariable UUID id, @RequestParam String path, @RequestParam(required = false) String ref) {
        if (ref != null && !ref.isBlank()) {
            return new FileContent(path, ref, repositories.readAt(actor(), id, ref, path));
        }
        return new FileContent(path, null, repositories.files(actor(), id).readAll(path));
    }
}
