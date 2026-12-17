package com.aisep.platform.infrastructure.web;

import com.aisep.shared.Correlation;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Answers 503 with Retry-After when the database is unreachable during a request (ERR-10), also for
 * failures before Spring MVC, such as loading the session from the database. It sits before the
 * session filter; failures inside controllers are mapped by {@link ProblemDetailsAdvice}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class DatabaseUnavailableFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(DatabaseUnavailableFilter.class);

    /** Also guards the error dispatch, which loads the session again. */
    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (RuntimeException | ServletException e) {
            if (!DatabaseUnavailable.is(e) || response.isCommitted()) {
                throw e;
            }
            log.warn("Request {} {} failed: database unavailable ({})", request.getMethod(), request.getRequestURI(), e.getClass().getSimpleName());
            response.resetBuffer();
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setHeader("Retry-After", DatabaseUnavailable.RETRY_AFTER_SECONDS);
            response.setContentType("application/problem+json");
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"type\":\"urn:aisep:problem:database_unavailable\",\"title\":\"Service Unavailable\","
                    + "\"status\":503,\"detail\":\"" + DatabaseUnavailable.DETAIL + "\",\"code\":\"DATABASE_UNAVAILABLE\","
                    + "\"correlationId\":\"" + Correlation.currentOrNew().replaceAll("[^A-Za-z0-9-]", "") + "\"}");
        }
    }
}
