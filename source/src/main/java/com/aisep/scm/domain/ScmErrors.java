package com.aisep.scm.domain;

import com.aisep.shared.AisepException;
import org.springframework.http.HttpStatus;

/** Errors of the source control module; messages are safe to show and never contain credentials. */
public final class ScmErrors {

    private ScmErrors() {}

    /** The Git provider refused the call or could not be reached. */
    public static final class ProviderError extends AisepException {
        private static final long serialVersionUID = 1L;

        public ProviderError(String userMessage) {
            super("PROVIDER_ERROR", HttpStatus.BAD_GATEWAY, userMessage);
        }

        public ProviderError(String userMessage, Throwable cause) {
            super("PROVIDER_ERROR", HttpStatus.BAD_GATEWAY, userMessage, cause);
        }
    }

    /** The credential was rejected by the provider. */
    public static final class InvalidCredential extends AisepException {
        private static final long serialVersionUID = 1L;

        public InvalidCredential(String userMessage) {
            super("INVALID_CREDENTIAL", HttpStatus.UNPROCESSABLE_CONTENT, userMessage);
        }
    }

    /** An archive or path breaks a safety rule (FR-SCM-006, SEC-33). */
    public static final class UnsafeContent extends AisepException {
        private static final long serialVersionUID = 1L;

        public UnsafeContent(String code, String userMessage) {
            super(code, HttpStatus.UNPROCESSABLE_CONTENT, userMessage);
        }
    }

    /**
     * Everything else allows the operation but it is destructive and no approved authorization for
     * this target is available (BR-20). The message tells the user what to request.
     */
    public static final class AuthorizationRequired extends AisepException {
        private static final long serialVersionUID = 1L;

        public AuthorizationRequired(String operation, String target) {
            super("AUTHORIZATION_REQUIRED", HttpStatus.FORBIDDEN, "This needs an approved destructive-operation authorization ("
                    + operation + " for " + target + "). Request one under Approvals; the project owner approves it.");
        }
    }

    /** The project has no repository, or its working copy is not ready yet. */
    public static final class NotReady extends AisepException {
        private static final long serialVersionUID = 1L;

        public NotReady(String code, String userMessage) {
            super(code, HttpStatus.CONFLICT, userMessage);
        }
    }
}
