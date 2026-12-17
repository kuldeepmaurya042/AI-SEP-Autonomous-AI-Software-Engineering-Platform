package com.aisep.intake.infrastructure;

import com.aisep.platform.api.LimitsProperties;
import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import com.aisep.shared.Errors;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Upload size limits (FR-DOC-004, NFR-CAP-02), editable at runtime (FR-CFG-002) with
 * {@code aisep.limits.upload-file-mb} and {@code upload-project-mb} as defaults. The per-file limit
 * cannot exceed {@code aisep.limits.upload-ceiling-mb}, the servlet's multipart limit.
 */
@Component
public class UploadLimits implements SettingsSection {

    static final String SECTION = "uploads";
    private static final long MB = 1024L * 1024L;

    private final LimitsProperties defaults;
    private final ObjectProvider<RuntimeSettings> settings;

    UploadLimits(LimitsProperties defaults, ObjectProvider<RuntimeSettings> settings) {
        this.defaults = defaults;
        this.settings = settings;
    }

    public int maxFileMb() {
        return settings.getObject().values(SECTION).integer("maxFileMb");
    }

    public long maxFileBytes() {
        return maxFileMb() * MB;
    }

    public int maxProjectMb() {
        return settings.getObject().values(SECTION).integer("maxProjectMb");
    }

    public long maxProjectBytes() {
        return maxProjectMb() * MB;
    }

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String title() {
        return "Upload limits";
    }

    @Override
    public String description() {
        return "Largest uploaded document and total document storage per project. Defaults come from aisep.limits.";
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public List<SettingField> fields() {
        return List.of(
                SettingField.integer("maxFileMb", "Largest file", defaults.uploadFileMb(), 1, defaults.uploadCeilingMb(), "MB",
                        "Per uploaded file; at most aisep.limits.upload-ceiling-mb (" + defaults.uploadCeilingMb() + " MB)."),
                SettingField.integer("maxProjectMb", "Documents per project", defaults.uploadProjectMb(), 1, 1_000_000, "MB",
                        "Total size of all document versions of one project."));
    }

    @Override
    public void validate(RuntimeSettings.Values proposed) {
        if (proposed.integer("maxFileMb") > proposed.integer("maxProjectMb")) {
            throw new Errors.BadRequest("INVALID_SETTING", "The largest file cannot be larger than the documents per project.");
        }
    }
}
