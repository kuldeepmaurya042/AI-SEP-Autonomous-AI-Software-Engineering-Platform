package com.aisep.securitytesting.api;

import java.util.List;
import java.util.UUID;

/** Open security findings, for the delivery summary and release evaluation (FR-ORC-015, FR-SCN-009, BR-41). */
public interface FindingQuery {

    /**
     * {@code confirmed} is false for AI-REVIEW findings that still need confirmation evidence; they
     * are listed but not counted as confirmed (FR-SCN-005).
     */
    record OpenFinding(String key, String title, String severity, String status, String tool, boolean confirmed) {}

    List<OpenFinding> openFindings(UUID projectId);
}
