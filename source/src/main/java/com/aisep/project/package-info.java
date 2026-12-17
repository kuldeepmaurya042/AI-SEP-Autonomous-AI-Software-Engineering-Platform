/**
 * Projects: membership and project roles, ownership and its transfer, settings and target scope,
 * and the project lifecycle state machine. Provides the project-level checks of the access
 * decision (SRS 4.2, 6.1; FR-PRJ; BR-10..14; SDD 3.1, 7.2).
 */
@ApplicationModule(displayName = "Project")
@NullMarked
package com.aisep.project;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
