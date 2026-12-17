package com.aisep.orchestration.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A task as the Orchestrator proposed it. {@code capability} is optional; when given it must match
 * the stage, so a crafted payload cannot bind a stage to another capability.
 */
public record ProposedTask(String key, String title, String description, String stage, @Nullable String capability,
        List<String> dependsOn, List<String> requirementKeys) {}
