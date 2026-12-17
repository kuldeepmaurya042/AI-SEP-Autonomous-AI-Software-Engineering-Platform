package com.aisep.securitytesting.domain;

/** What a scope target is (FR-SCN-001, FR-SCN-002). */
public enum TargetType {
    /** A sandbox test environment of the project, named by its test-environment asset. */
    TEST_ENVIRONMENT(false),
    /** The project's source snapshot (read-only). */
    SOURCE(false),
    /** A registered sandbox image (runtime images of the test environment). */
    IMAGE(false),
    /** A SonarQube project key on the administrator's SonarQube server. */
    SONARQUBE_PROJECT(false),
    /** Anything outside the sandbox: needs a destructive-operation authorization naming it. */
    EXTERNAL_URL(true);

    private final boolean external;

    TargetType(boolean external) {
        this.external = external;
    }

    public boolean external() {
        return external;
    }
}
