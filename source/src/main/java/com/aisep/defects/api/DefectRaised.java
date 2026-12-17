package com.aisep.defects.api;

import java.util.UUID;

/** A defect was raised; orchestration starts a fix when the project is executing (SDD 7, fix loop). */
public record DefectRaised(UUID projectId, UUID defectId, String key, String title, String severity, String source,
        UUID raisedBy) {}
