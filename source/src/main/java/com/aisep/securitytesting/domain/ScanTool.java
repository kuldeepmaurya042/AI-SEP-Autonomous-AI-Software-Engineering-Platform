package com.aisep.securitytesting.domain;

import java.util.Set;

/** The scanners of FR-SCN-003 and the targets each accepts. */
public enum ScanTool {
    ZAP_BASELINE("zap", Set.of(TargetType.TEST_ENVIRONMENT, TargetType.EXTERNAL_URL)),
    ZAP_ACTIVE("zap", Set.of(TargetType.TEST_ENVIRONMENT, TargetType.EXTERNAL_URL)),
    TRIVY_FS("trivy", Set.of(TargetType.SOURCE)),
    TRIVY_CONFIG("trivy", Set.of(TargetType.SOURCE)),
    TRIVY_SECRET("trivy", Set.of(TargetType.SOURCE)),
    TRIVY_IMAGE("trivy", Set.of(TargetType.IMAGE)),
    DEPENDENCY_CHECK("depcheck", Set.of(TargetType.SOURCE)),
    SONARQUBE("", Set.of(TargetType.SONARQUBE_PROJECT));

    private final String imageName;
    private final Set<TargetType> targets;

    ScanTool(String imageName, Set<TargetType> targets) {
        this.imageName = imageName;
        this.targets = targets;
    }

    /** The registered scanner image name; empty for SonarQube (fetched over its Web API). */
    public String imageName() {
        return imageName;
    }

    public boolean accepts(TargetType type) {
        return targets.contains(type);
    }

    public Set<TargetType> targets() {
        return targets;
    }

    /** The report family that normalizes this tool's output. */
    public String family() {
        return name().startsWith("ZAP") ? "ZAP" : name().startsWith("TRIVY") ? "TRIVY" : name();
    }
}
