package com.aisep.platform.spi;

import java.time.Duration;

/**
 * A <em>Test connection</em> action for one integration (FR-CFG-003). The check contacts the real
 * service with the configured credentials; nothing is reported as working unless this check
 * succeeded (BR-32).
 */
public interface ConnectionCheck {

    /** Stable name, for example {@code smtp}. */
    String name();

    String title();

    /** False when the integration is not configured; the check is then not attempted. */
    boolean configured();

    /** Contacts the service. Must not throw: failures are a {@code FAILED} result with the reason. */
    Result check();

    enum Status { OK, FAILED, NOT_CONFIGURED }

    /** Outcome of a check; {@code detail} never contains a credential. */
    record Result(Status status, String detail, Duration elapsed) {

        public static Result ok(String detail, Duration elapsed) {
            return new Result(Status.OK, detail, elapsed);
        }

        public static Result failed(String detail, Duration elapsed) {
            return new Result(Status.FAILED, detail, elapsed);
        }
    }
}
