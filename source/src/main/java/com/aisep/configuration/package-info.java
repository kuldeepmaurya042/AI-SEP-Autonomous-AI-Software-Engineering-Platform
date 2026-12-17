/**
 * Administration of runtime settings and integrations (FR-CFG-002, FR-CFG-003, FR-CFG-005; SDD
 * 17.2): the settings sections and connection checks that modules contribute through
 * {@code platform.spi}, presented, changed and tested here with access control and audit, and the
 * product's licence notices.
 */
@ApplicationModule(displayName = "Configuration")
@NullMarked
package com.aisep.configuration;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
