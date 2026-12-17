package com.aisep.governance.api;

import com.aisep.access.api.ContentScope;
import com.aisep.shared.AisepException;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * The check before every AI provider call (FR-AIG-004, BR-50): every content item in the request is
 * tagged with its scope, and the call is made only if every scope has an approved, unrevoked opt-in
 * for the project. Read fresh each time, so a revocation applies at the next step (FR-AIG-005).
 */
public interface ContentGate {

    boolean allows(UUID projectId, Set<ContentScope> scopes);

    /** Throws {@link ContentBlocked} unless {@link #allows} holds. */
    default void require(UUID projectId, Set<ContentScope> scopes) {
        if (!allows(projectId, scopes)) {
            throw new ContentBlocked();
        }
    }

    /** The provider call is not made: some content has no approved opt-in. */
    final class ContentBlocked extends AisepException {
        private static final long serialVersionUID = 1L;

        public ContentBlocked() {
            super("OPT_IN_REQUIRED", HttpStatus.UNPROCESSABLE_CONTENT,
                    "Cloud AI processing is not approved for this content in this project.");
        }
    }
}
