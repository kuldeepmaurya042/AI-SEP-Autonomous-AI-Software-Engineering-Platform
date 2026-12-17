package com.aisep.requirements.api;

import java.util.UUID;

/** A Developer asked for a change to the approved architecture (FR-AGT-004, BR-24). */
public record ArchitectureChangeRequested(UUID projectId, String acrKey, String title, String description, UUID requestedBy) {}
