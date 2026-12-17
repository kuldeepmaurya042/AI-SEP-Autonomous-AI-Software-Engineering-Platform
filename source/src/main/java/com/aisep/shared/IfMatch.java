package com.aisep.shared;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;

/**
 * Optimistic locking over HTTP (ERR-04, NFR-REL-04): a resource's ETag is its version, and an update
 * must send it back in {@code If-Match}. A missing header is 428; a stale one is 409 from the service.
 */
public final class IfMatch {

    private static final Pattern VALUE = Pattern.compile("^(?:W/)?\"(\\d+)\"$");

    private IfMatch() {}

    public static String etag(long version) {
        return "\"" + version + "\"";
    }

    /** The version named by an {@code If-Match} header. */
    public static long version(@Nullable String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new PreconditionRequired();
        }
        Matcher m = VALUE.matcher(ifMatch.trim());
        if (!m.matches()) {
            throw new Errors.BadRequest("IF_MATCH_INVALID", "If-Match must be the ETag you last read.");
        }
        return Long.parseLong(m.group(1));
    }

    /** An update arrived without saying which version it changes. */
    public static final class PreconditionRequired extends AisepException {
        private static final long serialVersionUID = 1L;

        public PreconditionRequired() {
            super("PRECONDITION_REQUIRED", HttpStatus.PRECONDITION_REQUIRED, "Send the If-Match header with the ETag you last read.");
        }
    }
}
