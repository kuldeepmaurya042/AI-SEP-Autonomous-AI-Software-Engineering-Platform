package com.aisep.access.infrastructure;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecision.DenyReason;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Audience;
import com.aisep.access.api.OperationSpec;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Enforces {@link RequiresAccess} on every controller method (SDD 5.4, "Web request" row). An
 * endpoint without the annotation is refused (deny by default, SEC-01). The project is resolved
 * on the server from the path, never taken from the request body (SEC-02).
 */
@Component
public class AccessEnforcementInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AccessEnforcementInterceptor.class);

    private final AccessDecisions decisions;
    private final Map<String, ProjectResolver> resolvers;

    AccessEnforcementInterceptor(AccessDecisions decisions, List<ProjectResolver> resolvers) {
        this.decisions = decisions;
        this.resolvers = resolvers.stream().collect(Collectors.toMap(ProjectResolver::resourceType, Function.identity()));
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true; // static resources, not API endpoints
        }
        if (request.getDispatcherType() == DispatcherType.ERROR) {
            // The container's error dispatch renders the status of a request that already failed; it
            // reaches no data and performs no operation, so it needs no declaration (D-250).
            return true;
        }
        RequiresAccess declaration = declarationOf(method);
        if (declaration == null) {
            log.error("Endpoint {} has no @RequiresAccess and is refused", method.getShortLogMessage());
            throw new AccessDenied(DenyReason.POLICY_UNAVAILABLE);
        }
        OperationSpec spec = declaration.value().spec();
        if (spec.audience() == Audience.PUBLIC) {
            return true;
        }
        UUID userId = currentUserId().orElseThrow(() -> new AccessDenied(DenyReason.NOT_AUTHENTICATED));
        if (spec.audience() == Audience.SELF) {
            return true; // the security filter chain has already checked the session state
        }
        UUID projectId = null;
        if (spec.projectScoped()) {
            Map<String, String> variables = pathVariables(request);
            if (!declaration.projectIdParam().isEmpty()) {
                projectId = parseUuid(variables.get(declaration.projectIdParam()))
                        .orElseThrow(() -> new AccessDenied(DenyReason.PROJECT_REQUIRED, true));
            } else {
                ProjectResolver resolver = resolvers.get(declaration.resourceType());
                String resourceId = variables.get(declaration.resourceIdParam());
                if (resolver == null || resourceId == null) {
                    throw new AccessDenied(DenyReason.POLICY_UNAVAILABLE);
                }
                projectId = resolver.projectOf(resourceId)
                        .orElseThrow(() -> new AccessDenied(DenyReason.PROJECT_REQUIRED, true));
            }
        }
        AccessDecision decision = decisions.decide(AccessRequest.of(userId, declaration.value(), projectId));
        if (decision instanceof AccessDecision.Deny deny) {
            // Non-members must not learn whether a project or resource exists (ERR-02).
            boolean hide = spec.projectScoped()
                    && (deny.reason() == DenyReason.NOT_A_MEMBER || deny.reason() == DenyReason.PROJECT_NOT_FOUND);
            throw new AccessDenied(deny.reason(), hide);
        }
        return true;
    }

    static @Nullable RequiresAccess declarationOf(HandlerMethod method) {
        RequiresAccess onMethod = AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), RequiresAccess.class);
        return onMethod != null
                ? onMethod
                : AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), RequiresAccess.class);
    }

    /** The signed-in user's ID (the principal name), if any. */
    public static Optional<UUID> currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        return parseUuid(authentication.getName());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> pathVariables(HttpServletRequest request) {
        Object value = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        return value instanceof Map<?, ?> map ? (Map<String, String>) map : Map.of();
    }

    private static Optional<UUID> parseUuid(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
