package com.aisep.jobs.infrastructure;

import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.platform.api.LimitsProperties;
import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Concurrency limit of each job class (FR-ORC-011, NFR-CAP-02, NFR-SCL-01). The defaults come from
 * {@code aisep.limits.*}; administrators change them at runtime (FR-CFG-002). A raised limit lets
 * waiting jobs start at the next poll; a lowered one lets running jobs finish and starts no new
 * ones until the class is below the new limit.
 */
@Component
class ConcurrencyLimits implements SettingsSection {

    static final String SECTION = "limits";
    static final int MAX = 200;

    private final LimitsProperties defaults;
    private final ObjectProvider<RuntimeSettings> settings;

    ConcurrencyLimits(LimitsProperties defaults, ObjectProvider<RuntimeSettings> settings) {
        this.defaults = defaults;
        this.settings = settings;
    }

    int limit(ConcurrencyClass cls) {
        return settings.getObject().values(SECTION).integer(field(cls));
    }

    static String field(ConcurrencyClass cls) {
        return switch (cls) {
            case AGENT_SESSION -> "agentSessions";
            case BUILD -> "builds";
            case TEST -> "tests";
            case SCAN -> "scans";
            case PARSE -> "parses";
            case RENDER -> "renders";
            case GIT -> "gitOperations";
            case SYSTEM -> "systemTasks";
        };
    }

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String title() {
        return "Concurrency limits";
    }

    @Override
    public String description() {
        return "How many jobs of each kind run at the same time; further jobs wait in the queue. Defaults come from aisep.limits.";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public List<SettingField> fields() {
        return List.of(
                SettingField.integer("agentSessions", "Agent sessions", defaults.agentSessions(), 1, MAX, "at a time",
                        "AI agent sessions of all projects together."),
                SettingField.integer("builds", "Builds", defaults.builds(), 1, MAX, "at a time", "Sandbox build runs."),
                SettingField.integer("tests", "Test runs", defaults.tests(), 1, MAX, "at a time", "Sandbox test runs."),
                SettingField.integer("scans", "Security scans", defaults.scans(), 1, MAX, "at a time", "Security scan runs."),
                SettingField.integer("parses", "Document parsing", defaults.parses(), 1, MAX, "at a time", "Uploaded documents parsed in the sandbox."),
                SettingField.integer("renders", "Document rendering", defaults.renders(), 1, MAX, "at a time", "Generated documents rendered."),
                SettingField.integer("gitOperations", "Git operations", defaults.gitOperations(), 1, MAX, "at a time",
                        "Clones, pulls, pushes and imports."),
                SettingField.integer("systemTasks", "System tasks", defaults.systemTasks(), 1, MAX, "at a time",
                        "Maintenance jobs such as purges."));
    }
}
