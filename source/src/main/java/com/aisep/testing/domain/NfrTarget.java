package com.aisep.testing.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A measurable target for a non-functional test case, taken from a baselined non-functional
 * requirement (FR-TST-007). k6 thresholds are generated from it, so k6 itself decides whether the
 * target was met (SDD 11.1). The value must appear in the requirement's text, so a model cannot
 * invent a target the requirement does not state.
 *
 * @param requirementKey the non-functional requirement the target comes from
 * @param metric one of {@link #METRICS}
 * @param operator {@code <}, {@code <=}, {@code >} or {@code >=}
 * @param value the number as written in the requirement
 */
public record NfrTarget(String requirementKey, String metric, String operator, BigDecimal value) {

    /** Supported metrics and how each maps to a k6 metric and expression. */
    public static final Map<String, String> METRICS = Map.of(
            "response_time_p95_ms", "http_req_duration:p(95)",
            "response_time_p99_ms", "http_req_duration:p(99)",
            "response_time_avg_ms", "http_req_duration:avg",
            "response_time_max_ms", "http_req_duration:max",
            "error_rate_percent", "http_req_failed:rate",
            "throughput_rps", "http_reqs:rate");

    private static final List<String> OPERATORS = List.of("<", "<=", ">", ">=");

    public NfrTarget {
        if (!METRICS.containsKey(metric)) {
            throw new IllegalArgumentException("Unknown metric " + metric + "; use one of " + METRICS.keySet());
        }
        if (!OPERATORS.contains(operator)) {
            throw new IllegalArgumentException("Operator must be one of " + OPERATORS);
        }
        if (value.signum() < 0) {
            throw new IllegalArgumentException("The target value cannot be negative");
        }
    }

    /** The k6 metric name, e.g. {@code http_req_duration}. */
    public String k6Metric() {
        return METRICS.get(metric).split(":")[0];
    }

    /** The k6 threshold expression, e.g. {@code p(95)<500} or {@code rate<0.01}. */
    public String k6Expression() {
        String aggregate = METRICS.get(metric).split(":")[1];
        BigDecimal v = metric.equals("error_rate_percent") ? value.movePointLeft(2) : value;
        return aggregate + operator + v.stripTrailingZeros().toPlainString();
    }

    /** True when {@code requirementText} states the value (as a whole number token). */
    public boolean statedIn(String requirementText) {
        String plain = value.stripTrailingZeros().toPlainString();
        return Pattern.compile("(?<![\\d.])" + Pattern.quote(plain) + "(?!\\d|\\.\\d)").matcher(requirementText.replace(",", ""))
                .find();
    }
}
