package com.aisep.platform.api;

import com.aisep.shared.AisepException;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * Per-user request limits for expensive actions started from the web (SEC-15): uploads and job
 * submissions. Limits are runtime settings (section {@code rate-limits}). Sign-in, password reset
 * and MFA have their own limits in the identity module.
 */
public interface RateLimits {

    enum Category { UPLOAD, JOB_SUBMISSION }

    /** Counts one action of the subject; throws {@link Exceeded} once the per-minute limit is used up. */
    void acquire(Category category, String subject);

    /**
     * Like {@link #acquire} but only inside a web request: work started by jobs, schedules or agents
     * is limited by the job queue's concurrency limits instead.
     */
    void acquireForWebRequest(Category category, String subject);

    /** Too many requests; the response carries {@code Retry-After}. */
    final class Exceeded extends AisepException {
        private static final long serialVersionUID = 1L;
        private final long retryAfterSeconds;

        public Exceeded(String what, long retryAfterSeconds) {
            super("RATE_LIMITED", HttpStatus.TOO_MANY_REQUESTS, "Too many " + what + " in a short time. Try again in "
                    + retryAfterSeconds + " seconds.");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        @Override
        public Map<String, String> responseHeaders() {
            return Map.of("Retry-After", Long.toString(retryAfterSeconds));
        }
    }
}
