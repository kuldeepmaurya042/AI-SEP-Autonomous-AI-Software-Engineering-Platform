package com.aisep.approval.api;

/** The six checkpoints (FR-APR-001). The requirement baseline is required in both modes (FR-APR-002). */
public enum Checkpoint {
    REQUIREMENT_BASELINE,
    ARCHITECTURE,
    DEVELOPMENT_PLAN,
    DEVELOPMENT_COMPLETION,
    TESTING_COMPLETION,
    FINAL_RELEASE,
    /**
     * Approval of one release deliverable document (FR-DGN-011, D-178). Not one of the six workflow
     * checkpoints: it has no policy switch, is always required for a submitted document and allows one
     * open request per document rather than per project.
     */
    DOCUMENT_DELIVERABLE;

    /** True for the six workflow checkpoints of FR-APR-001. */
    public boolean workflow() {
        return this != DOCUMENT_DELIVERABLE;
    }
}
