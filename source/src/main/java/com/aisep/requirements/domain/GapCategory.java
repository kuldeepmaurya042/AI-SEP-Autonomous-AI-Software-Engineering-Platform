package com.aisep.requirements.domain;

/** The 12 gap categories the Analyst must cover in every questionnaire round (FR-REQ-021, spec §9). */
public enum GapCategory {
    MISSING,
    AMBIGUOUS,
    CONTRADICTORY,
    TECHNOLOGY,
    INFRASTRUCTURE,
    DATABASE,
    SECURITY,
    INTEGRATION,
    PERFORMANCE,
    ACCEPTANCE_CRITERIA,
    OPERATIONAL,
    BACKUP_RECOVERY
}
