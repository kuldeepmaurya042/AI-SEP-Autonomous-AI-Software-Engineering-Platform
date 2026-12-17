package com.aisep.execution.api;

import java.io.IOException;
import java.io.InputStream;

/** Files for a sandbox workspace: visited one by one, so large trees are streamed. */
public interface WorkspaceInput {

    /** Receives each regular file with a path relative to the workspace root. */
    interface FileVisitor {
        void file(String relativePath, long size, boolean executable, InputStream content) throws IOException;
    }

    void visit(FileVisitor visitor) throws IOException;
}
