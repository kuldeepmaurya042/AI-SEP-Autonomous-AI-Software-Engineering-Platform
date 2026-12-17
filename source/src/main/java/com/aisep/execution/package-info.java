/**
 * Execution environment: hardened single-use sandboxes on a separate execution host reached over
 * mutual TLS, admin-registered images by digest, per-run internal networks, the egress proxy, run
 * evidence, orphan reaping and manual build/test runs (SRS FR-EXE, SEC-30..33, ERR-08; SDD 9).
 */
@ApplicationModule(displayName = "Execution")
@NullMarked
package com.aisep.execution;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
