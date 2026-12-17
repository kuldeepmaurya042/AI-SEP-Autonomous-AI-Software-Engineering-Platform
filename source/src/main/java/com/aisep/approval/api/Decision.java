package com.aisep.approval.api;

/** What the Owner (or an administrator overriding) decides at a checkpoint (FR-APR-005). */
public enum Decision {
    APPROVED,
    REJECTED,
    CHANGES_REQUESTED
}
