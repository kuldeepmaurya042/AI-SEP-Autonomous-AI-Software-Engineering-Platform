package com.aisep.access.spi;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** AI budgets (SRS 4.4 step 9), implemented by the AI usage module. */
public interface BudgetPolicy {

    /** True when the user's or the project's monthly budget is used up. */
    boolean exhausted(UUID userId, @Nullable UUID projectId);
}
