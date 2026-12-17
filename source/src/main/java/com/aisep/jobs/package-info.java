/**
 * Durable job queue in PostgreSQL: leases, idempotent submission, retries with backoff, a step
 * journal for non-idempotent side effects, cancellation and progress events (SDD 7.1, ADR-08).
 */
@ApplicationModule(displayName = "Jobs")
@NullMarked
package com.aisep.jobs;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
