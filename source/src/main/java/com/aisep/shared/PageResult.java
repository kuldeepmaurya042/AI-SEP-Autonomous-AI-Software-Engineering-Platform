package com.aisep.shared;

import java.util.List;

/** One page of a list response: {@code {items, page, size, total}} (SDD 13.1). */
public record PageResult<T>(List<T> items, int page, int size, long total) {

    public static final int MAX_SIZE = 200;

    public PageResult {
        items = List.copyOf(items);
    }

    /** Clamps a requested page size to the allowed range. */
    public static int clampSize(int requested) {
        if (requested < 1) {
            return 20;
        }
        return Math.min(requested, MAX_SIZE);
    }
}
