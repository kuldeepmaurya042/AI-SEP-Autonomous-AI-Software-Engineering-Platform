package com.aisep.identity.api;

import com.aisep.shared.AisepException;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Access to the principal of the current request. */
public final class CurrentUser {

    private CurrentUser() {}

    public static Optional<AisepPrincipal> get() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AisepPrincipal p) {
            return Optional.of(p);
        }
        return Optional.empty();
    }

    /** The principal of a fully authenticated session; otherwise 401. */
    public static AisepPrincipal require() {
        return get().orElseThrow(NotAuthenticated::new);
    }

    /** No authenticated user on this request. */
    public static final class NotAuthenticated extends AisepException {
        private static final long serialVersionUID = 1L;

        public NotAuthenticated() {
            super("NOT_AUTHENTICATED", HttpStatus.UNAUTHORIZED, "Sign in to continue.");
        }
    }
}
