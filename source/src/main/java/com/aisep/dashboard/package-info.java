/**
 * Read-only dashboards (FR-DSH-001, FR-DSH-002; SDD 3.1 {@code dashboard}). Modules contribute
 * administrator indicators and user panels through {@code spi}; this module only assembles them
 * and applies the access rules, so each panel shows only projects the user may read.
 */
@ApplicationModule(displayName = "Dashboard")
@NullMarked
package com.aisep.dashboard;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
