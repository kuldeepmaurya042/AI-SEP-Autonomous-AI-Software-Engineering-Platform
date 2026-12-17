package com.aisep.jobs.spi;

import com.aisep.jobs.api.ConcurrencyClass;

/**
 * Lets a module hold back jobs of a class while something they need is unavailable (ERR-09): the
 * worker pool claims no job of a class a gate refuses, so those jobs wait queued instead of failing.
 * Jobs already running are not affected by the gate.
 */
public interface ClaimGate {

    boolean mayClaim(ConcurrencyClass cls);
}
