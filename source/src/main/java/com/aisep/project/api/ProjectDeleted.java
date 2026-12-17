package com.aisep.project.api;

import java.util.UUID;

/**
 * Published after a project was hard-deleted (FR-PRJ-011), so modules that keep project files
 * outside the database (repositories, working copies) can remove them.
 */
public record ProjectDeleted(UUID projectId, String key) {}
