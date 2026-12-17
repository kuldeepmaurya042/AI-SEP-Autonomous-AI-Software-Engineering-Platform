package com.aisep.identity.web;

import com.aisep.identity.api.AisepPrincipal;
import com.aisep.identity.api.SessionState;
import com.aisep.identity.application.Tokens;
import com.aisep.identity.infrastructure.AdminCookie;
import com.aisep.identity.infrastructure.SecurityProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

/**
 * Puts a principal into the session. Every change of session state also changes the session ID,
 * which defeats session fixation (FR-AUTH-003).
 */
@Component
class SessionSupport {

    private final SecurityContextRepository contextRepository;
    private final SecurityProperties properties;

    SessionSupport(SecurityContextRepository contextRepository, SecurityProperties properties) {
        this.contextRepository = contextRepository;
        this.properties = properties;
    }

    void establish(HttpServletRequest request, HttpServletResponse response, AisepPrincipal principal) {
        UsernamePasswordAuthenticationToken authentication = UsernamePasswordAuthenticationToken.authenticated(
                principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + principal.role().name()),
                        new SimpleGrantedAuthority(principal.state().authority())));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        if (request.getSession(false) != null) {
            request.changeSessionId();
        } else {
            request.getSession(true);
        }
        contextRepository.saveContext(context, request, response);
        if (principal.isAdmin() && principal.state() == SessionState.FULL) {
            AdminCookie.issue(request, response, Tokens.newToken(), properties.secureCookies());
        }
    }

    void end(HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
        AdminCookie.clear(response, properties.secureCookies());
    }

    String sessionId(HttpServletRequest request) {
        return request.getSession(true).getId();
    }
}
