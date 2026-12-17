package com.aisep.access.api;

/** What an administrator who is not a member of the project may do (SRS 4.2, last column). */
public enum AdminAccess {
    /** Nothing beyond what membership grants. */
    NONE,
    /** Read-only; every such access is audited. */
    READ,
    /** May perform the operation (manage members, archive, override with justification). */
    ACT
}
