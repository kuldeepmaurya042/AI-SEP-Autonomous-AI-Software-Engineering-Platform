package com.aisep.ai.api;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Published once per budget and month when spend crosses the warning threshold ({@code level} =
 * the warning percentage) or the limit ({@code level} = 100) (FR-AIU-005). Notifications (M17)
 * deliver it to the user, the project Owner and administrators.
 */
public record AiBudgetThresholdReached(String scope, UUID subjectId, String period, int level, BigDecimal spent,
        BigDecimal limit) {}
