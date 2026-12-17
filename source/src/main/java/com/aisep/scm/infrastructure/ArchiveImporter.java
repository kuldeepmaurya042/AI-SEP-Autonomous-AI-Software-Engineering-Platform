package com.aisep.scm.infrastructure;

import com.aisep.scm.domain.SafePaths;
import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.Repository;
import org.springframework.stereotype.Component;

/**
 * Checks archives before anything is written (FR-SCM-005, -006): absolute paths, {@code ..},
 * symlinks pointing outside the root, more files than allowed and a larger expanded size than
 * allowed are refused. Sizes are counted from the bytes actually read, never from headers.
 *
 * <p>A source ZIP never touches the filesystem: its files are written straight into Git objects.
 * A zipped repository has to be extracted, and then may contain no symlinks at all.
 */
@Component
public class ArchiveImporter {

    /** A tree built from a source ZIP. */
    public record ImportedTree(ObjectId treeId, int files, long bytes) {}

    private final ScmProperties properties;

    public ArchiveImporter(ScmProperties properties) {
        this.properties = properties;
    }

    private record Entry(ZipArchiveEntry zip, String path) {}

    /**
     * Reads every file of a source ZIP into blobs of {@code repo} and returns the tree. A single
     * top-level folder is stripped (archives downloaded from Git hosts have one); {@code .git}
     * folders and macOS metadata are skipped.
     */
    public ImportedTree zipToTree(Path zipPath, Repository repo) {
        try (ZipFile zip = ZipFile.builder().setPath(zipPath).get(); ObjectInserter inserter = repo.newObjectInserter()) {
            List<Entry> entries = checkedEntries(zip, true);
            String strip = commonTopFolder(entries);
            DirCache cache = DirCache.newInCore();
            DirCacheBuilder builder = cache.builder();
            Set<String> seen = new HashSet<>();
            long total = 0;
            int files = 0;
            for (Entry e : entries) {
                if (e.path().startsWith("__MACOSX/") || SafePaths.isGitInternal(e.path())) {
                    continue;
                }
                String path = !strip.isEmpty() && e.path().startsWith(strip) ? e.path().substring(strip.length()) : e.path();
                if (path.isEmpty() || SafePaths.isGitInternal(path) || path.endsWith(".DS_Store")) {
                    continue;
                }
                if (!seen.add(path)) {
                    throw new ScmErrors.UnsafeContent("DUPLICATE_ENTRY", "The archive contains \"" + path + "\" twice.");
                }
                DirCacheEntry entry;
                try {
                    entry = new DirCacheEntry(path);
                } catch (IllegalArgumentException invalid) {
                    throw new ScmErrors.UnsafeContent("UNSAFE_PATH", "The path \"" + path + "\" is not allowed in Git.");
                }
                if (e.zip().isUnixSymlink()) {
                    String target = zip.getUnixSymlink(e.zip());
                    if (!SafePaths.symlinkStaysInside(path, target)) {
                        throw new ScmErrors.UnsafeContent("UNSAFE_SYMLINK", "The link \"" + path + "\" points outside the archive.");
                    }
                    byte[] bytes = target.getBytes(StandardCharsets.UTF_8);
                    entry.setFileMode(FileMode.SYMLINK);
                    entry.setObjectId(inserter.insert(Constants.OBJ_BLOB, bytes));
                    total += bytes.length;
                } else {
                    Path spool = Files.createTempFile("aisep-import-", ".blob");
                    try {
                        long size;
                        try (InputStream in = zip.getInputStream(e.zip()); OutputStream out = Files.newOutputStream(spool)) {
                            size = copyLimited(in, out, properties.maxImportSize().toBytes() - total);
                        }
                        total += size;
                        try (InputStream in = Files.newInputStream(spool)) {
                            entry.setObjectId(inserter.insert(Constants.OBJ_BLOB, size, in));
                        }
                        entry.setLength(size);
                    } finally {
                        Files.deleteIfExists(spool);
                    }
                    entry.setFileMode((e.zip().getUnixMode() & 0111) != 0 ? FileMode.EXECUTABLE_FILE : FileMode.REGULAR_FILE);
                }
                builder.add(entry);
                files++;
            }
            if (files == 0) {
                throw new ScmErrors.UnsafeContent("EMPTY_ARCHIVE", "The archive contains no files.");
            }
            for (String path : seen) {
                for (int slash = path.indexOf('/'); slash > 0; slash = path.indexOf('/', slash + 1)) {
                    if (seen.contains(path.substring(0, slash))) {
                        throw new ScmErrors.UnsafeContent("PATH_CONFLICT",
                                "The archive has a file and a folder named \"" + path.substring(0, slash) + "\".");
                    }
                }
            }
            try {
                builder.finish();
            } catch (IllegalStateException conflict) {
                throw new ScmErrors.UnsafeContent("PATH_CONFLICT", "The archive has a file and a folder with the same name.");
            }
            ObjectId tree;
            try {
                tree = cache.writeTree(inserter);
            } catch (Exception conflict) {
                throw new ScmErrors.UnsafeContent("PATH_CONFLICT", "The archive has a file and a folder with the same name.");
            }
            inserter.flush();
            return new ImportedTree(tree, files, total);
        } catch (IOException e) {
            throw new ScmErrors.UnsafeContent("INVALID_ARCHIVE", "The file is not a readable ZIP archive.");
        }
    }

    /**
     * Extracts a ZIP that contains a Git repository into {@code target} and returns the folder that
     * holds it (a bare repository or a folder with {@code .git}). Symlinks are refused.
     */
    public Path extractRepository(Path zipPath, Path target) {
        try (ZipFile zip = ZipFile.builder().setPath(zipPath).get()) {
            List<Entry> entries = checkedEntries(zip, false);
            long total = 0;
            for (Entry e : entries) {
                if (e.zip().isUnixSymlink()) {
                    throw new ScmErrors.UnsafeContent("UNSAFE_SYMLINK", "A repository archive may not contain links.");
                }
                Path out = target.resolve(e.path()).normalize();
                if (!out.startsWith(target)) {
                    throw new ScmErrors.UnsafeContent("UNSAFE_PATH", "The path \"" + e.path() + "\" is not allowed.");
                }
                Files.createDirectories(out.getParent());
                try (InputStream in = zip.getInputStream(e.zip()); OutputStream os = Files.newOutputStream(out)) {
                    total += copyLimited(in, os, properties.maxImportSize().toBytes() - total);
                }
            }
            return findRepository(target);
        } catch (IOException e) {
            throw new ScmErrors.UnsafeContent("INVALID_ARCHIVE", "The file is not a readable ZIP archive.");
        }
    }

    private List<Entry> checkedEntries(ZipFile zip, boolean allowSymlinks) {
        List<Entry> entries = new ArrayList<>();
        for (ZipArchiveEntry e : Collections.list(zip.getEntries())) {
            String path = SafePaths.normalize(e.getName());
            if (e.isDirectory()) {
                continue;
            }
            if (!allowSymlinks && e.isUnixSymlink()) {
                throw new ScmErrors.UnsafeContent("UNSAFE_SYMLINK", "A repository archive may not contain links.");
            }
            entries.add(new Entry(e, path));
            if (entries.size() > properties.maxImportFiles()) {
                throw new ScmErrors.UnsafeContent("TOO_MANY_FILES",
                        "The archive has more than " + properties.maxImportFiles() + " files.");
            }
        }
        return entries;
    }

    private static String commonTopFolder(List<Entry> entries) {
        String top = null;
        for (Entry e : entries) {
            int slash = e.path().indexOf('/');
            if (slash < 0) {
                return "";
            }
            String first = e.path().substring(0, slash + 1);
            if (first.equals("__MACOSX/")) {
                continue;
            }
            if (top == null) {
                top = first;
            } else if (!top.equals(first)) {
                return "";
            }
        }
        return top == null || top.equals(".git/") ? "" : top;
    }

    private long copyLimited(InputStream in, OutputStream out, long remaining) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long n = 0;
        int r;
        while ((r = in.read(buf)) > 0) {
            n += r;
            if (n > remaining) {
                throw new ScmErrors.UnsafeContent("ARCHIVE_TOO_LARGE",
                        "The expanded archive is larger than " + properties.maxImportSize() + ".");
            }
            out.write(buf, 0, r);
        }
        return n;
    }

    private static Path findRepository(Path root) throws IOException {
        List<Path> candidates = new ArrayList<>();
        try (var walk = Files.walk(root, 3)) {
            walk.filter(Files::isDirectory).forEach(d -> {
                if (Files.isRegularFile(d.resolve("HEAD")) && Files.isDirectory(d.resolve("objects"))
                        && Files.isDirectory(d.resolve("refs"))) {
                    candidates.add(d);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        if (candidates.size() != 1) {
            throw new ScmErrors.UnsafeContent("NOT_A_REPOSITORY",
                    candidates.isEmpty() ? "The archive does not contain a Git repository."
                            : "The archive contains more than one Git repository.");
        }
        return candidates.getFirst();
    }
}
