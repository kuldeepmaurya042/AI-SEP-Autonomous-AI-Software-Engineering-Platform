package com.aisep.project.application;

import com.aisep.shared.AisepException;
import org.springframework.http.HttpStatus;

/** Errors of the project module. */
public final class ProjectErrors {

    private ProjectErrors() {}

    static AisepException rule(String code, String message) {
        return new Simple(code, HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    static AisepException conflict(String code, String message) {
        return new Simple(code, HttpStatus.CONFLICT, message);
    }

    static AisepException stale() {
        return new Simple("STALE_VERSION", HttpStatus.PRECONDITION_FAILED, "Someone else changed this. Reload and try again.");
    }

    static final class Simple extends AisepException {
        private static final long serialVersionUID = 1L;

        Simple(String code, HttpStatus status, String message) {
            super(code, status, message);
        }
    }
}
