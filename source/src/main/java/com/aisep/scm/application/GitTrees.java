package com.aisep.scm.application;

import com.aisep.scm.domain.SafePaths;
import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

/** Reading committed trees: listing, file content and ZIP export of a branch (SDD 8.2). */
public final class GitTrees {

    public record TreeEntry(String path, boolean directory, long size) {}

    public record TreeListing(String ref, String commit, List<TreeEntry> entries) {}

    private GitTrees() {}

    private static ObjectId commitOf(Repository repo, String ref) throws IOException {
        for (String candidate : List.of(Constants.R_HEADS + ref, Constants.R_REMOTES + "origin/" + ref)) {
            ObjectId id = repo.resolve(candidate);
            if (id != null) {
                return id;
            }
        }
        throw new ScmErrors.UnsafeContent("UNKNOWN_REF", "The branch " + ref + " does not exist or has no commits.");
    }

    public static TreeListing list(Path workdir, String ref, String path, long readMax) {
        String dir = SafePaths.normalizeOrRoot(path);
        try (Git git = Git.open(workdir.toFile()); RevWalk walk = new RevWalk(git.getRepository())) {
            Repository repo = git.getRepository();
            RevCommit commit = walk.parseCommit(commitOf(repo, ref));
            List<TreeEntry> out = new ArrayList<>();
            try (TreeWalk tw = new TreeWalk(repo)) {
                if (dir.isEmpty()) {
                    tw.addTree(commit.getTree());
                } else {
                    try (TreeWalk sub = TreeWalk.forPath(repo, dir, commit.getTree())) {
                        if (sub == null || !sub.getFileMode(0).equals(FileMode.TREE)) {
                            throw new ScmErrors.UnsafeContent("NOT_A_FOLDER", "\"" + dir + "\" is not a folder on " + ref + ".");
                        }
                        tw.addTree(sub.getObjectId(0));
                    }
                }
                tw.setRecursive(false);
                while (tw.next()) {
                    boolean isDir = tw.getFileMode(0).equals(FileMode.TREE);
                    long size = isDir ? 0 : repo.getObjectDatabase().open(tw.getObjectId(0)).getSize();
                    out.add(new TreeEntry(dir.isEmpty() ? tw.getPathString() : dir + "/" + tw.getPathString(), isDir, size));
                }
            }
            return new TreeListing(ref, commit.name(), out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String read(Path workdir, String ref, String path, long readMax) {
        String file = SafePaths.normalize(path);
        try (Git git = Git.open(workdir.toFile()); RevWalk walk = new RevWalk(git.getRepository())) {
            Repository repo = git.getRepository();
            RevCommit commit = walk.parseCommit(commitOf(repo, ref));
            try (TreeWalk tw = TreeWalk.forPath(repo, file, commit.getTree())) {
                if (tw == null || tw.getFileMode(0).equals(FileMode.TREE)) {
                    throw new ScmErrors.UnsafeContent("NOT_FOUND_FILE", "There is no file \"" + file + "\" on " + ref + ".");
                }
                ObjectLoader loader = repo.open(tw.getObjectId(0));
                if (loader.getSize() > readMax) {
                    throw new ScmErrors.UnsafeContent("FILE_TOO_LARGE", file + " is larger than " + readMax + " bytes.");
                }
                byte[] bytes = loader.getBytes();
                for (int i = 0; i < Math.min(bytes.length, 8000); i++) {
                    if (bytes[i] == 0) {
                        throw new ScmErrors.UnsafeContent("BINARY_FILE", file + " is a binary file.");
                    }
                }
                try {
                    return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                } catch (CharacterCodingException e) {
                    throw new ScmErrors.UnsafeContent("BINARY_FILE", file + " is not UTF-8 text.");
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes the tree of {@code ref} as a ZIP, keeping executable bits and links. */
    public static void zip(Path workdir, String ref, OutputStream out) {
        try (Git git = Git.open(workdir.toFile()); RevWalk walk = new RevWalk(git.getRepository());
                ZipArchiveOutputStream zip = new ZipArchiveOutputStream(out)) {
            Repository repo = git.getRepository();
            RevCommit commit = walk.parseCommit(commitOf(repo, ref));
            try (TreeWalk tw = new TreeWalk(repo)) {
                tw.addTree(commit.getTree());
                tw.setRecursive(true);
                while (tw.next()) {
                    FileMode mode = tw.getFileMode(0);
                    if (mode.equals(FileMode.GITLINK)) {
                        continue;
                    }
                    ZipArchiveEntry e = new ZipArchiveEntry(tw.getPathString());
                    e.setTime(commit.getCommitTime() * 1000L);
                    if (mode.equals(FileMode.SYMLINK)) {
                        e.setUnixMode(0120777);
                    } else {
                        e.setUnixMode(mode.equals(FileMode.EXECUTABLE_FILE) ? 0100755 : 0100644);
                    }
                    zip.putArchiveEntry(e);
                    repo.open(tw.getObjectId(0)).copyTo(zip);
                    zip.closeArchiveEntry();
                }
            }
            zip.finish();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
