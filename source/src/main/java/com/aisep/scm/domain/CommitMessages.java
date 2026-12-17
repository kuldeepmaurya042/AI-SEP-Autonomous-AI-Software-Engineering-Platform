package com.aisep.scm.domain;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Commit messages with the AI-SEP trailers (FR-SCM-014, ISS-16). */
public final class CommitMessages {

    private CommitMessages() {}

    public static String withTrailers(String message, UUID userId, UUID projectId, @Nullable UUID jobId) {
        String body = message == null ? "" : message.strip().replace("\r\n", "\n");
        if (body.isEmpty()) {
            throw new ScmErrors.UnsafeContent("MESSAGE_REQUIRED", "A commit message is required.");
        }
        if (body.length() > 10_000) {
            throw new ScmErrors.UnsafeContent("MESSAGE_TOO_LONG", "The commit message is longer than 10,000 characters.");
        }
        // Trailers written by the caller are not trusted: only the platform sets AI-SEP trailers.
        body = body.lines().filter(l -> !l.regionMatches(true, 0, "AI-SEP-", 0, 7)).reduce((a, b) -> a + "\n" + b)
                .orElse("").strip();
        if (body.isEmpty()) {
            throw new ScmErrors.UnsafeContent("MESSAGE_REQUIRED", "A commit message is required.");
        }
        StringBuilder sb = new StringBuilder(body).append("\n\n");
        sb.append("AI-SEP-User: ").append(userId).append('\n');
        sb.append("AI-SEP-Project: ").append(projectId).append('\n');
        if (jobId != null) {
            sb.append("AI-SEP-Job: ").append(jobId).append('\n');
        }
        return sb.toString();
    }
}
