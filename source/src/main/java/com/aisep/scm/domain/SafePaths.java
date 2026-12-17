package com.aisep.scm.domain;

import java.util.ArrayDeque;
import java.util.Deque;

/** Relative paths inside a repository or archive (FR-SCM-006, SEC-33). */
public final class SafePaths {

    private SafePaths() {}

    /** The normalized relative path, or an {@link ScmErrors.UnsafeContent} for absolute or escaping paths. */
    public static String normalize(String path) {
        if (path == null || path.isEmpty() || path.indexOf('\0') >= 0 || path.startsWith("/") || path.startsWith("\\")
                || path.matches("^[A-Za-z]:.*") || path.length() > 4096) {
            throw unsafe(path);
        }
        Deque<String> parts = new ArrayDeque<>();
        for (String part : path.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                throw unsafe(path);
            }
            parts.addLast(part);
        }
        if (parts.isEmpty()) {
            throw unsafe(path);
        }
        return String.join("/", parts);
    }

    /** Like {@link #normalize} but an empty path (the root) is allowed and returned as "". */
    public static String normalizeOrRoot(String path) {
        if (path == null || path.isBlank() || path.equals("/") || path.equals(".")) {
            return "";
        }
        return normalize(path);
    }

    /**
     * True when a symlink at {@code linkPath} whose target is {@code target} stays inside the root.
     * Absolute targets never do.
     */
    public static boolean symlinkStaysInside(String linkPath, String target) {
        if (target == null || target.isEmpty() || target.startsWith("/") || target.startsWith("\\")
                || target.matches("^[A-Za-z]:.*") || target.indexOf('\0') >= 0) {
            return false;
        }
        Deque<String> parts = new ArrayDeque<>();
        String[] link = linkPath.split("/");
        for (int i = 0; i < link.length - 1; i++) {
            parts.addLast(link[i]);
        }
        for (String part : target.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                if (parts.isEmpty()) {
                    return false;
                }
                parts.removeLast();
            } else {
                parts.addLast(part);
            }
        }
        return true;
    }

    /** True for paths inside a {@code .git} directory at any level. */
    public static boolean isGitInternal(String normalized) {
        return normalized.equals(".git") || normalized.startsWith(".git/") || normalized.contains("/.git/")
                || normalized.endsWith("/.git");
    }

    private static ScmErrors.UnsafeContent unsafe(String path) {
        String shown = path == null ? "" : path.length() > 200 ? path.substring(0, 200) + "…" : path;
        return new ScmErrors.UnsafeContent("UNSAFE_PATH", "The path \"" + shown.replace("\0", "") + "\" is not allowed.");
    }
}
