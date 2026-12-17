package com.aisep.shared;

import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/** Correlation ID handling shared by the web layer, jobs, AI calls and sandboxes (NFR-OBS-03). */
public final class Correlation {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9-]{8,64}");

    private Correlation() {}

    /** Returns the incoming value if it is well formed, otherwise a fresh identifier. */
    public static String acceptOrCreate(@Nullable String incoming) {
        if (incoming != null && VALID.matcher(incoming).matches()) {
            return incoming;
        }
        return UUID.randomUUID().toString();
    }

    /** The correlation ID of the current thread, or a fresh one when none is set. */
    public static String currentOrNew() {
        String value = MDC.get(MDC_KEY);
        return value != null ? value : UUID.randomUUID().toString();
    }

    public static @Nullable String current() {
        return MDC.get(MDC_KEY);
    }
}
