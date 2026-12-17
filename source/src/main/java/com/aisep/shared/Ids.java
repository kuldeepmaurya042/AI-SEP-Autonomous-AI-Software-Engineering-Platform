package com.aisep.shared;

import com.github.f4b6a3.uuid.UuidCreator;
import java.util.UUID;

/** Generates primary keys. UUIDv7 values are time-ordered and index-friendly (SDD ADR-18). */
public final class Ids {

    private Ids() {}

    public static UUID newId() {
        return UuidCreator.getTimeOrderedEpoch();
    }
}
