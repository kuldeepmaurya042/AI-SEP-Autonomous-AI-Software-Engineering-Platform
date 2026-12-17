package com.aisep.testing.domain;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One result read from a machine-readable report (BR-30).
 *
 * @param caseKey the case the result belongs to, from the tag convention
 * @param testName the name in the report
 * @param status PASS, FAIL, BLOCKED or NOT_RUN as the report says
 * @param environment the browser or runner environment, empty when the report has none
 * @param message failure message or note
 * @param reportFile the evidence file the result came from
 * @param measurements metric values for non-functional results
 * @param thresholdsMet null when the report had no thresholds; otherwise whether all were met
 */
public record ParsedResult(String caseKey, String testName, String status, String environment, @Nullable Long durationMs,
        String message, String reportFile, Map<String, Object> measurements, @Nullable Boolean thresholdsMet) {}
