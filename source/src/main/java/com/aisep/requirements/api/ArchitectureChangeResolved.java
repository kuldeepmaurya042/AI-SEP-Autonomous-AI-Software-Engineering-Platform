package com.aisep.requirements.api;

import java.util.UUID;

/** The Architect answered an architecture change request. */
public record ArchitectureChangeResolved(UUID projectId, String acrKey, boolean accepted, String resolution) {}
