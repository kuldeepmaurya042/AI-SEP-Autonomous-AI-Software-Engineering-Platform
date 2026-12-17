package com.aisep.shared;

import org.springframework.http.HttpStatus;

/** Common error types used by several modules. Module-specific errors live in their modules. */
public final class Errors {

    private Errors() {}

    /** The requested resource does not exist or is not visible to the caller. */
    public static final class NotFound extends AisepException {
        private static final long serialVersionUID = 1L;

        public NotFound(String resource) {
            super("NOT_FOUND", HttpStatus.NOT_FOUND, resource + " was not found.");
        }
    }

    /** The caller may not do this; the message names no check (ERR-02). */
    public static final class Forbidden extends AisepException {
        private static final long serialVersionUID = 1L;

        public Forbidden() {
            super("ACCESS_DENIED", HttpStatus.FORBIDDEN, "You do not have access to this.");
        }
    }

    /** The request conflicts with the current state, for example a stale version. */
    public static final class Conflict extends AisepException {
        private static final long serialVersionUID = 1L;

        public Conflict(String code, String userMessage) {
            super(code, HttpStatus.CONFLICT, userMessage);
        }
    }

    /** The request is well formed but violates a business rule. */
    public static final class RuleViolation extends AisepException {
        private static final long serialVersionUID = 1L;

        public RuleViolation(String code, String userMessage) {
            super(code, HttpStatus.UNPROCESSABLE_CONTENT, userMessage);
        }
    }

    /** The request is malformed in a way bean validation does not cover. */
    public static final class BadRequest extends AisepException {
        private static final long serialVersionUID = 1L;

        public BadRequest(String code, String userMessage) {
            super(code, HttpStatus.BAD_REQUEST, userMessage);
        }
    }

    /** A payload is larger than the configured limit. */
    public static final class PayloadTooLarge extends AisepException {
        private static final long serialVersionUID = 1L;

        public PayloadTooLarge(String userMessage) {
            super("PAYLOAD_TOO_LARGE", HttpStatus.CONTENT_TOO_LARGE, userMessage);
        }
    }
}
