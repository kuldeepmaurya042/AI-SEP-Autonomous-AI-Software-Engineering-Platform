package com.aisep.jobs.spi;

import com.aisep.jobs.api.JobStatus;
import java.util.Objects;

/** The result a {@link JobHandler} returns. */
public sealed interface JobOutcome {

    record Succeeded(String resultJson) implements JobOutcome {
        public Succeeded {
            Objects.requireNonNull(resultJson, "resultJson");
        }
    }

    record Failed(String code, String message, boolean retryable) implements JobOutcome {
        public Failed {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(message, "message");
        }
    }

    record Paused(JobStatus status, String reason) implements JobOutcome {
        public Paused {
            if (!status.isPaused()) {
                throw new IllegalArgumentException(status + " is not a paused status");
            }
        }
    }

    record Cancelled(JobStatus status, String reason) implements JobOutcome {
        public Cancelled {
            if (status != JobStatus.CANCELLED && status != JobStatus.CANCELLED_PERMISSION) {
                throw new IllegalArgumentException(status + " is not a cancelled status");
            }
        }
    }

    static JobOutcome succeeded(String resultJson) {
        return new Succeeded(resultJson);
    }

    static JobOutcome succeeded() {
        return new Succeeded("{}");
    }

    static JobOutcome failed(String code, String message) {
        return new Failed(code, message, false);
    }

    static JobOutcome retryLater(String code, String message) {
        return new Failed(code, message, true);
    }

    static JobOutcome paused(JobStatus status, String reason) {
        return new Paused(status, reason);
    }

    static JobOutcome cancelled(String reason) {
        return new Cancelled(JobStatus.CANCELLED, reason);
    }

    static JobOutcome cancelledForPermission(String reason) {
        return new Cancelled(JobStatus.CANCELLED_PERMISSION, reason);
    }
}
