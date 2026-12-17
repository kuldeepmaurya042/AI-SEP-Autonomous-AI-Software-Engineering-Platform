package com.aisep.defects.domain;

import java.util.Set;

/** States of SRS 6.4, shared by defects and security findings (FR-DEF-001). */
public enum IssueStatus {
    NEW, ASSIGNED, IN_PROGRESS, FIXED, RETEST, CLOSED, REOPENED, REJECTED, DEFERRED, ACCEPTED_RISK;

    /** States that count as open in summaries and release checks. */
    public static final Set<IssueStatus> OPEN = Set.of(NEW, ASSIGNED, IN_PROGRESS, FIXED, RETEST, REOPENED);
}
