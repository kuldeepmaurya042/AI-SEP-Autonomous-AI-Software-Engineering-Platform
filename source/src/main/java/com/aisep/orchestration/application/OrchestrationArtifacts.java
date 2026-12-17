package com.aisep.orchestration.application;

import com.aisep.approval.spi.ArtifactHashSource;
import com.aisep.project.api.Stage;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Approvable artifacts of the orchestration module (FR-APR-006): the implementation plan and stage results. */
@Configuration
class OrchestrationArtifacts {

    @Bean
    ArtifactHashSource implementationPlanHashSource(ObjectProvider<PlanService> plans) {
        return new ArtifactHashSource() {
            @Override
            public String artifactType() {
                return ExecutionEngine.IMPLEMENTATION_PLAN;
            }

            @Override
            public Optional<String> currentHash(UUID projectId, String artifactId) {
                return projectId.toString().equals(artifactId) ? plans.getObject().implementationPlanHash(projectId) : Optional.empty();
            }
        };
    }

    @Bean
    ArtifactHashSource stageResultHashSource(ObjectProvider<ExecutionEngine> engine) {
        return new ArtifactHashSource() {
            @Override
            public String artifactType() {
                return ExecutionEngine.STAGE_RESULT;
            }

            @Override
            public Optional<String> currentHash(UUID projectId, String artifactId) {
                String prefix = projectId + ":";
                if (!artifactId.startsWith(prefix)) {
                    return Optional.empty();
                }
                try {
                    return Optional.of(engine.getObject().stageHash(projectId, Stage.valueOf(artifactId.substring(prefix.length()))));
                } catch (IllegalArgumentException e) {
                    return Optional.empty();
                }
            }
        };
    }
}
