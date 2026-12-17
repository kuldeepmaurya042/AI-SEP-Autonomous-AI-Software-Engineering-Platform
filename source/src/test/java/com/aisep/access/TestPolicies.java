package com.aisep.access;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.access.api.ProjectRole;
import com.aisep.access.spi.BudgetPolicy;
import com.aisep.access.spi.DestructiveAuthorizationPolicy;
import com.aisep.access.spi.OptInPolicy;
import com.aisep.access.spi.ProjectAccessPolicy;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Stand-ins for the policies of the project, governance, AI usage and approval modules, so the
 * access decision can be exercised with controlled answers. The project stand-in is primary over
 * the real project policy. State is set by each test.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestPolicies {

    public static final Map<String, ProjectRole> MEMBERS = new ConcurrentHashMap<>();
    public static volatile boolean stateAllows = true;
    public static volatile boolean optInCovers = true;
    public static volatile boolean budgetExhausted = false;
    public static volatile boolean destructiveAuthorized = true;

    public static void reset() {
        MEMBERS.clear();
        stateAllows = true;
        optInCovers = true;
        budgetExhausted = false;
        destructiveAuthorized = true;
    }

    public static void member(UUID project, UUID user, ProjectRole role) {
        MEMBERS.put(project + "/" + user, role);
    }

    @Bean
    @org.springframework.context.annotation.Primary
    ProjectAccessPolicy testProjectPolicy() {
        return new ProjectAccessPolicy() {
            @Override
            public boolean exists(UUID projectId) {
                return true;
            }

            @Override
            public Optional<ProjectRole> memberRole(UUID projectId, UUID userId) {
                return Optional.ofNullable(MEMBERS.get(projectId + "/" + userId));
            }

            @Override
            public boolean stateAllows(UUID projectId, Operation operation) {
                return stateAllows;
            }
        };
    }

    @Bean
    @org.springframework.context.annotation.Primary
    OptInPolicy testOptInPolicy() {
        return (UUID projectId, Set<ContentScope> scopes) -> optInCovers;
    }

    @Bean
    @org.springframework.context.annotation.Primary
    BudgetPolicy testBudgetPolicy() {
        return (UUID userId, @Nullable UUID projectId) -> budgetExhausted;
    }

    @Bean
    @org.springframework.context.annotation.Primary
    DestructiveAuthorizationPolicy testDestructivePolicy() {
        return (UUID userId, @Nullable UUID projectId, Operation operation, @Nullable String target) -> destructiveAuthorized;
    }
}
