package com.aisep.scm.infrastructure;

import com.aisep.scm.domain.SafePaths;
import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.jspecify.annotations.Nullable;

/**
 * File access inside one working copy (SDD 8.3). Every path is resolved against the root; paths
 * that escape it, pass through links or point into {@code .git} are refused; sizes are limited.
 * Writing is a separate method so callers can check {@code CODE_WRITE} first (FR-SCM-015).
 */
public final class WorkspaceFileSystem {

    public record Entry(String path, boolean directory, long size) {}

    public record Match(String path, int line, String text) {}

    /** A slice of a text file. */
    public record TextSlice(String path, String content, int firstLine, int lastLine, int totalLines, long size) {}

    private final Path root;
    private final long readMax;
    private final long writeMax;

    public WorkspaceFileSystem(Path root, long readMax, long writeMax) {
        this.root = root.toAbsolutePath().normalize();
        this.readMax = readMax;
        this.writeMax = writeMax;
    }

    public Path root() {
        return root;
    }

    /** Resolves a relative path; "" is the root. Refuses escapes, links and {@code .git}. */
    public Path resolve(String relative) {
        String normalized = SafePaths.normalizeOrRoot(relative);
        if (!normalized.isEmpty() && SafePaths.isGitInternal(normalized)) {
            throw new ScmErrors.UnsafeContent("UNSAFE_PATH", "Paths inside .git are not accessible.");
        }
        Path p = normalized.isEmpty() ? root : root.resolve(normalized).normalize();
        if (!p.startsWith(root)) {
            throw new ScmErrors.UnsafeContent("UNSAFE_PATH", "The path leaves the working copy.");
        }
        Path walk = root;
        for (Path part : root.relativize(p)) {
            walk = walk.resolve(part);
            if (Files.isSymbolicLink(walk)) {
                throw new ScmErrors.UnsafeContent("UNSAFE_PATH", "Links in the working copy are not followed: " + root.relativize(walk));
            }
        }
        return p;
    }

    private String rel(Path p) {
        return root.relativize(p).toString().replace('\\', '/');
    }

    public List<Entry> list(String relative, boolean recursive, int max) {
        Path dir = resolve(relative);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new ScmErrors.UnsafeContent("NOT_A_FOLDER", "\"" + relative + "\" is not a folder of the working copy.");
        }
        List<Entry> out = new ArrayList<>();
        try {
            Files.walkFileTree(dir, java.util.Set.of(), recursive ? Integer.MAX_VALUE : 1, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    if (d.equals(dir)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (d.getFileName().toString().equals(".git")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    out.add(new Entry(rel(d), true, 0));
                    return out.size() >= max ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    if (attrs.isDirectory()) {
                        if (!f.getFileName().toString().equals(".git")) {
                            out.add(new Entry(rel(f), true, 0));
                        }
                    } else if (attrs.isRegularFile()) {
                        out.add(new Entry(rel(f), false, attrs.size()));
                    }
                    return out.size() >= max ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        out.sort((a, b) -> a.path().compareTo(b.path()));
        return out;
    }

    /** Reads lines {@code first..last} (1-based, inclusive; null = to the end) of a text file. */
    public TextSlice read(String relative, int first, @Nullable Integer last) {
        Path f = regularFile(relative);
        String text = text(f, relative);
        String[] lines = text.split("\n", -1);
        int total = text.endsWith("\n") ? lines.length - 1 : lines.length;
        int from = Math.max(1, first);
        int to = last == null ? total : Math.min(total, Math.max(from, last));
        StringBuilder sb = new StringBuilder();
        for (int i = from; i <= to && i <= total; i++) {
            String line = lines[i - 1];
            sb.append(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line).append('\n');
        }
        return new TextSlice(rel(f), sb.toString(), from, Math.min(to, total), total, size(f));
    }

    /** Whole text of a file, for the file view. */
    public String readAll(String relative) {
        Path f = regularFile(relative);
        return text(f, relative);
    }

    public List<Match> search(String query, boolean regex, String relative, int max) {
        if (query == null || query.isEmpty() || query.length() > 500) {
            throw new ScmErrors.UnsafeContent("INVALID_QUERY", "Search for 1 to 500 characters.");
        }
        Pattern pattern;
        try {
            pattern = regex ? Pattern.compile(query) : Pattern.compile(Pattern.quote(query));
        } catch (PatternSyntaxException e) {
            throw new ScmErrors.UnsafeContent("INVALID_QUERY", "The regular expression is invalid: " + e.getDescription());
        }
        List<Match> out = new ArrayList<>();
        for (Entry e : list(relative, true, 50_000)) {
            if (e.directory() || e.size() > readMax) {
                continue;
            }
            String content;
            try {
                content = text(root.resolve(e.path()), e.path());
            } catch (ScmErrors.UnsafeContent binary) {
                continue;
            }
            String[] lines = content.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (pattern.matcher(lines[i]).find()) {
                    String line = lines[i].length() > 300 ? lines[i].substring(0, 300) + "…" : lines[i];
                    out.add(new Match(e.path(), i + 1, line));
                    if (out.size() >= max) {
                        return out;
                    }
                }
            }
        }
        return out;
    }

    public long write(String relative, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > writeMax) {
            throw new ScmErrors.UnsafeContent("FILE_TOO_LARGE", "Files written by tools are limited to " + writeMax + " bytes.");
        }
        Path f = resolve(relative);
        if (f.equals(root) || Files.isDirectory(f, LinkOption.NOFOLLOW_LINKS)) {
            throw new ScmErrors.UnsafeContent("NOT_A_FILE", "\"" + relative + "\" is a folder.");
        }
        try {
            Path parent = f.getParent();
            Files.createDirectories(parent);
            resolve(rel(parent).isEmpty() ? "" : rel(parent));
            Files.write(f, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.length;
    }

    /** Replaces exactly one occurrence of {@code oldText}. */
    public void edit(String relative, String oldText, String newText) {
        if (oldText == null || oldText.isEmpty()) {
            throw new ScmErrors.UnsafeContent("INVALID_EDIT", "The text to replace is empty.");
        }
        Path f = regularFile(relative);
        String content = text(f, relative);
        int at = content.indexOf(oldText);
        if (at < 0) {
            throw new ScmErrors.UnsafeContent("EDIT_NOT_FOUND", "The text to replace was not found in " + relative + ".");
        }
        if (content.indexOf(oldText, at + 1) >= 0) {
            throw new ScmErrors.UnsafeContent("EDIT_AMBIGUOUS",
                    "The text to replace occurs more than once in " + relative + "; include more context.");
        }
        write(relative, content.substring(0, at) + newText + content.substring(at + oldText.length()));
    }

    public void delete(String relative) {
        Path f = regularFile(relative);
        try {
            Files.delete(f);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path regularFile(String relative) {
        Path f = resolve(relative);
        if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            throw new ScmErrors.UnsafeContent("NOT_FOUND_FILE", "There is no file \"" + relative + "\" in the working copy.");
        }
        return f;
    }

    private static long size(Path f) {
        try {
            return Files.size(f);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String text(Path f, String relative) {
        long size = size(f);
        if (size > readMax) {
            throw new ScmErrors.UnsafeContent("FILE_TOO_LARGE", relative + " is larger than " + readMax + " bytes.");
        }
        byte[] bytes;
        try (InputStream in = Files.newInputStream(f, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes((int) readMax + 1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (int i = 0; i < Math.min(bytes.length, 8000); i++) {
            if (bytes[i] == 0) {
                throw new ScmErrors.UnsafeContent("BINARY_FILE", relative + " is a binary file.");
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ScmErrors.UnsafeContent("BINARY_FILE", relative + " is not UTF-8 text.");
        }
    }
}
