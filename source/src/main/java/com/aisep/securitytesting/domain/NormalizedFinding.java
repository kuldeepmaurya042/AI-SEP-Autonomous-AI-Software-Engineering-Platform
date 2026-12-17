package com.aisep.securitytesting.domain;

import com.aisep.defects.domain.Severity;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A finding as read from a tool's own report (FR-SCN-004). The fingerprint identifies the same
 * problem across runs of the same check, so a re-run can tell whether it is still present.
 */
public record NormalizedFinding(String tool, String ruleId, String title, String description, @Nullable Integer cwe,
        Severity severity, Map<String, Object> location, String fingerprint) {

    public NormalizedFinding {
        title = title.length() > 300 ? title.substring(0, 297) + "…" : title;
        description = description.length() > 20_000 ? description.substring(0, 20_000) + "…" : description;
        fingerprint = fingerprint.length() > 500 ? fingerprint.substring(0, 500) : fingerprint;
    }
}
