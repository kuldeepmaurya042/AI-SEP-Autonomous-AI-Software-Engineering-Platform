package com.aisep.shared;

import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;

/**
 * Base class of all expected application errors. Each carries a stable machine-readable code and
 * the HTTP status it maps to. The message must be safe to show to users (ERR-01).
 */
public abstract class AisepException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;
    private final HttpStatus status;

    protected AisepException(String code, HttpStatus status, String userMessage) {
        super(userMessage);
        this.code = Objects.requireNonNull(code, "code");
        this.status = Objects.requireNonNull(status, "status");
    }

    protected AisepException(String code, HttpStatus status, String userMessage, Throwable cause) {
        super(userMessage, cause);
        this.code = Objects.requireNonNull(code, "code");
        this.status = Objects.requireNonNull(status, "status");
    }

    public String code() {
        return code;
    }

    public HttpStatus status() {
        return status;
    }

    /** Extra response headers, for example {@code Retry-After}. */
    public Map<String, String> responseHeaders() {
        return Map.of();
    }
}
