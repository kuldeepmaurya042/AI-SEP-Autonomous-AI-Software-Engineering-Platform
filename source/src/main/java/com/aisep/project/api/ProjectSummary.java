package com.aisep.project.api;

import java.util.Set;
import java.util.UUID;

/** Read model of a project for other modules. */
public record ProjectSummary(UUID id, String key, String name, UUID ownerId, ProjectState state,
        AutonomyMode autonomyMode, RepositoryMode repositoryMode, Set<Stage> targetScope) {}
