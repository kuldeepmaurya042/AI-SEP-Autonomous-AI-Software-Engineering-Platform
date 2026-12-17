package com.aisep.access.api;

import java.util.Arrays;
import java.util.Optional;

/**
 * The independently grantable agent capabilities (SRS 4.3, FR-PRM-001). The Orchestrator and the
 * Requirements Analyst are built in and need none. Each constant has a row in the
 * {@code capabilities} table with the same key and id; a new agent type adds both (FR-PRM-005).
 */
public enum Capability {
    ARCHITECT(1, "Architect", "ARCHITECT_ACCESS"),
    DEVELOPER(2, "Developer", "DEVELOPER_ACCESS"),
    TESTER(3, "Tester", "TESTER_ACCESS"),
    SECURITY_TESTER(4, "Security Tester", "SECURITY_TESTER_ACCESS"),
    DOCUMENTATION(5, "Documentation", "DOCUMENTATION_ACCESS");

    private final int id;
    private final String label;
    private final String permissionFlag;

    Capability(int id, String label, String permissionFlag) {
        this.id = id;
        this.label = label;
        this.permissionFlag = permissionFlag;
    }

    public int id() {
        return id;
    }

    public String label() {
        return label;
    }

    /** The name used in the SRS and the UI, e.g. {@code ARCHITECT_ACCESS}. */
    public String permissionFlag() {
        return permissionFlag;
    }

    public static Optional<Capability> byId(int id) {
        return Arrays.stream(values()).filter(c -> c.id == id).findFirst();
    }

    /** Accepts the key ({@code ARCHITECT}) or the permission flag ({@code ARCHITECT_ACCESS}). */
    public static Optional<Capability> parse(String value) {
        return Arrays.stream(values())
                .filter(c -> c.name().equalsIgnoreCase(value) || c.permissionFlag.equalsIgnoreCase(value))
                .findFirst();
    }
}
