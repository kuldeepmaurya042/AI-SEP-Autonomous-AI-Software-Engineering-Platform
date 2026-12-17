/**
 * Security testing: confirmed security test scopes, scans in the sandbox (ZAP, Trivy,
 * Dependency-Check) and SonarQube imports, findings normalized from the tools' own reports, AI
 * review findings kept apart until confirmed with evidence, the shared issue lifecycle with
 * verification by re-running the originating check, threat models and the security assessment
 * report (SRS FR-SCN-001..009, BR-41; SDD 11.3).
 */
@ApplicationModule(displayName = "Security testing")
@NullMarked
package com.aisep.securitytesting;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
