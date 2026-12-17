package com.aisep.requirements.domain;

/** Checklists the Analyst applies as lenses; they yield questions only, never designs or tests (FR-REQ-022, ISS-10). */
public enum AnalysisLens {
    ARCHITECTURE,
    TESTABILITY,
    SECURITY,
    OPERATIONS
}
