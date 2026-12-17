package com.aisep.approval.application;

import com.aisep.access.spi.ProjectResolver;
import com.aisep.approval.infrastructure.JdbcApprovalStore;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Server-side project resolution for approval resources (SEC-02). */
@Configuration(proxyBeanMethods = false)
class ApprovalResolvers {

    @Bean
    ProjectResolver approvalResolver(JdbcApprovalStore store) {
        return resolver("approval", id -> store.projectOfApproval(id));
    }

    @Bean
    ProjectResolver destructiveAuthorizationResolver(JdbcApprovalStore store) {
        return resolver("destructive-authorization", id -> store.projectOfAuthorization(id));
    }

    private static ProjectResolver resolver(String type, java.util.function.Function<UUID, Optional<UUID>> lookup) {
        return new ProjectResolver() {
            @Override
            public String resourceType() {
                return type;
            }

            @Override
            public Optional<UUID> projectOf(String resourceId) {
                try {
                    return lookup.apply(UUID.fromString(resourceId));
                } catch (IllegalArgumentException e) {
                    return Optional.empty();
                }
            }
        };
    }
}
