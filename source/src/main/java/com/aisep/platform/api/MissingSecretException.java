package com.aisep.platform.api;

/**
 * Raised at start-up when a mandatory secret is missing or malformed. The message names the
 * setting but never contains its value (FR-CFG-004).
 */
public class MissingSecretException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final String settingName;

    public MissingSecretException(String settingName, String reason) {
        super("Required secret " + settingName + " is not usable: " + reason);
        this.settingName = settingName;
    }

    public String settingName() {
        return settingName;
    }
}
