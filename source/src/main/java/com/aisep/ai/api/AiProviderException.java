package com.aisep.ai.api;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * A provider call failed. {@code retryable} covers rate limits, overload, server errors and
 * timeouts (FR-AI-011); {@code retryAfter} is the provider's hint when it sent one. The usage
 * reported before the failure, if any, is kept so it can be recorded.
 */
public class AiProviderException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;
    private final boolean retryable;
    private final transient @Nullable Duration retryAfter;
    private final transient @Nullable AiUsage partialUsage;
    private final int status;

    public AiProviderException(String code, String message, boolean retryable, @Nullable Duration retryAfter, int status,
            @Nullable AiUsage partialUsage, @Nullable Throwable cause) {
        super(message, cause);
        this.code = code;
        this.retryable = retryable;
        this.retryAfter = retryAfter;
        this.status = status;
        this.partialUsage = partialUsage;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }

    public @Nullable Duration retryAfter() {
        return retryAfter;
    }

    /** HTTP status when there was one, otherwise 0. */
    public int status() {
        return status;
    }

    public @Nullable AiUsage partialUsage() {
        return partialUsage;
    }
}
