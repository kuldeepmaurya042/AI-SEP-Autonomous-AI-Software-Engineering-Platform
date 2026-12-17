package com.aisep.securitytesting.api;

import java.util.List;
import java.util.UUID;

/**
 * New confirmed Critical or High findings (from a scan, or an AI review finding confirmed with
 * evidence). While the project executes, development gets a fix task (SDD 7.2 step 6).
 */
public record SecurityFindingsRaised(UUID projectId, List<String> keys, List<String> titles, UUID requestedBy) {}
