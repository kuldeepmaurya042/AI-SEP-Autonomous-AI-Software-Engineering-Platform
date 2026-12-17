package com.aisep.access.api;

import com.aisep.shared.AisepException;
import org.springframework.http.HttpStatus;

/**
 * Thrown when an access decision denies. The response is a plain 403 (or 404 when revealing the
 * resource would leak its existence) and never says which check failed (ERR-02).
 */
public final class AccessDenied extends AisepException {

    private static final long serialVersionUID = 1L;

    private final transient AccessDecision.DenyReason reason;

    public AccessDenied(AccessDecision.DenyReason reason) {
        this(reason, false);
    }

    public AccessDenied(AccessDecision.DenyReason reason, boolean hideExistence) {
        super(hideExistence ? "NOT_FOUND" : "ACCESS_DENIED",
                hideExistence ? HttpStatus.NOT_FOUND : HttpStatus.FORBIDDEN,
                hideExistence ? "The resource was not found." : "You do not have permission to do this.");
        this.reason = reason;
    }

    /** For logs and tests only; never put into a response. */
    public AccessDecision.DenyReason reason() {
        return reason;
    }
}
