package com.aisep.identity.infrastructure;

import com.aisep.identity.api.AisepPrincipal;
import com.aisep.identity.api.SessionState;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Second cookie for administrators, {@code SameSite=Strict} and scoped to {@code /api/v1/admin}.
 * Admin requests must carry it with the value bound to the session (FR-AUTH-002, SDD 5.2).
 */
public final class AdminCookie extends OncePerRequestFilter {

    public static final String COOKIE = "AISEP_ADMIN";
    public static final String PATH = "/api/v1/admin";
    static final String SESSION_ATTRIBUTE = "aisep.adminToken";

    private final ProblemResponses problems;

    AdminCookie(ProblemResponses problems) {
        this.problems = problems;
    }

    /** Issues the cookie for a fully authenticated administrator session. */
    public static void issue(HttpServletRequest request, HttpServletResponse response, String token, boolean secure) {
        HttpSession session = request.getSession();
        session.setAttribute(SESSION_ATTRIBUTE, token);
        response.addHeader("Set-Cookie", ResponseCookie.from(COOKIE, token)
                .httpOnly(true).secure(secure).sameSite("Strict").path(PATH).build().toString());
    }

    public static void clear(HttpServletResponse response, boolean secure) {
        response.addHeader("Set-Cookie", ResponseCookie.from(COOKIE, "")
                .httpOnly(true).secure(secure).sameSite("Strict").path(PATH).maxAge(0).build().toString());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(PATH + "/") && !request.getRequestURI().equals(PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AisepPrincipal principal
                && principal.isAdmin() && principal.state() == SessionState.FULL) {
            HttpSession session = request.getSession(false);
            Object expected = session == null ? null : session.getAttribute(SESSION_ATTRIBUTE);
            String presented = cookieValue(request);
            if (!(expected instanceof String value) || presented == null
                    || !MessageDigest.isEqual(value.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8))) {
                problems.write(response, HttpStatus.FORBIDDEN, "ADMIN_SESSION_REQUIRED",
                        "Administrator requests must come from the signed-in AI-SEP window.");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private static @Nullable String cookieValue(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (COOKIE.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
