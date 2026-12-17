package com.aisep.requirements.application;

import com.aisep.approval.spi.ArtifactHashSource;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Current hashes of the artifacts the REQUIREMENT_BASELINE checkpoint approves (FR-APR-005): a
 * baseline draft is current while the live requirement set still hashes to its frozen content; a
 * change request's content never changes.
 */
@Configuration(proxyBeanMethods = false)
class RequirementArtifacts {

    @Bean
    ArtifactHashSource baselineHashSource(JdbcRequirementStore store,
            org.springframework.beans.factory.ObjectProvider<BaselineService> baselines) {
        return new ArtifactHashSource() {
            @Override
            public String artifactType() {
                return BaselineService.BASELINE_ARTIFACT;
            }

            @Override
            public Optional<String> currentHash(UUID projectId, String artifactId) {
                return store.baseline(UUID.fromString(artifactId)).filter(b -> b.projectId().equals(projectId))
                        .filter(b -> "PENDING_APPROVAL".equals(b.status()) || "APPROVED".equals(b.status()))
                        .map(b -> "PENDING_APPROVAL".equals(b.status()) ? baselines.getObject().currentHash(projectId) : b.contentHash());
            }
        };
    }

    @Bean
    ArtifactHashSource changeRequestHashSource(
            org.springframework.beans.factory.ObjectProvider<BaselineService> baselines) {
        return new ArtifactHashSource() {
            @Override
            public String artifactType() {
                return BaselineService.CHANGE_ARTIFACT;
            }

            @Override
            public Optional<String> currentHash(UUID projectId, String artifactId) {
                return baselines.getObject().changeRequestHash(projectId, UUID.fromString(artifactId));
            }
        };
    }

    /** The architecture package approved at the ARCHITECTURE checkpoint (FR-APR-006). */
    @Bean
    ArtifactHashSource architectureHashSource(ObjectProvider<ArchitectureService> architecture) {
        return new ArtifactHashSource() {
            @Override
            public String artifactType() {
                return com.aisep.requirements.api.ArchitectureQuery.PACKAGE_ARTIFACT;
            }

            @Override
            public Optional<String> currentHash(UUID projectId, String artifactId) {
                ArchitectureService a = architecture.getObject();
                return projectId.toString().equals(artifactId) && a.artifactCount(projectId) > 0
                        ? Optional.of(a.packageHash(projectId)) : Optional.empty();
            }
        };
    }
}
