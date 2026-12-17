/**
 * Source control: the project's one repository (local, GitHub or GitLab), archive import and
 * export, the server-side working copy, file and Git tools for agents, pull/merge requests and the
 * sandbox snapshot. All Git work runs in the JAR with JGit; credentials never leave it
 * (SRS FR-SCM-001..016; SDD 8; ADR-09).
 */
@ApplicationModule(displayName = "Source control")
@NullMarked
package com.aisep.scm;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
