package com.aisep.execution.infrastructure;

import java.util.ArrayList;
import java.util.List;

/** Validation of relative paths in workspaces and archives (SEC-33). */
public final class WorkspacePaths {

    private WorkspacePaths() {}

    /** Returns the normalized relative path, or throws if it is absolute, escapes or is empty. */
    public static String normalize(String path) {
        if (path == null || path.isEmpty() || path.indexOf('\0') >= 0 || path.startsWith("/") || path.startsWith("\\")
                || path.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("Unsafe path: " + path);
        }
        List<String> parts = new ArrayList<>();
        for (String part : path.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                throw new IllegalArgumentException("Unsafe path: " + path);
            }
            parts.add(part);
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("Unsafe path: " + path);
        }
        return String.join("/", parts);
    }
}
