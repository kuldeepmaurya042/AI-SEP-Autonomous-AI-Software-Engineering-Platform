package com.aisep.jobs.spi;

import org.jspecify.annotations.Nullable;

/**
 * Journal state of a step. {@code STARTED} after a restart means the outcome is unknown: the
 * handler must check the remote side before retrying.
 */
public record StepState(String stepKey, Status status, @Nullable String externalRef) {

    public enum Status {
        NONE,
        STARTED,
        COMPLETED
    }

    public static StepState none(String stepKey) {
        return new StepState(stepKey, Status.NONE, null);
    }
}
