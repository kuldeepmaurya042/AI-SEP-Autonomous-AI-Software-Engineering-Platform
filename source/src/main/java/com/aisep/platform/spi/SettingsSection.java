package com.aisep.platform.spi;

import com.aisep.platform.api.RuntimeSettings;
import java.util.List;

/**
 * A group of runtime-editable settings owned by one module (FR-CFG-002, SDD 17.2). The module
 * declares the fields with their defaults from {@code application.yml} and reads the effective
 * values through {@link RuntimeSettings}; administrators change them in the UI, the change is
 * stored in {@code platform_settings}, versioned and audited, and takes effect without a restart.
 */
public interface SettingsSection {

    /** Stable key, for example {@code limits}; lower case and dashes. */
    String key();

    String title();

    String description();

    /** Position on the settings screen. */
    int order();

    List<SettingField> fields();

    /**
     * Checks a proposed set of effective values beyond the per-field rules (for example one value
     * not above another). Throw {@code Errors.BadRequest} to refuse.
     */
    default void validate(RuntimeSettings.Values proposed) {}
}
