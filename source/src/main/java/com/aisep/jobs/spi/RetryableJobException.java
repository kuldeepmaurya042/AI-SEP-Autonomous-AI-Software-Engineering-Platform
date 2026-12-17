package com.aisep.jobs.spi;

/** A transient failure: the job is retried with exponential backoff while attempts remain. */
public class RetryableJobException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    public RetryableJobException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public RetryableJobException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
