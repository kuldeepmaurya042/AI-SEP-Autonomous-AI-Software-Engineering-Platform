package com.aisep.audit.infrastructure;

import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Audit retention (DATA-09). The default, 0, keeps records indefinitely. AI-SEP never deletes audit
 * records itself: records older than the retention period are shown to administrators and archived by
 * the operator with {@code deployment/audit-archive.sh}, which leaves a chain anchor.
 */
@Component
class AuditRetentionSettings implements SettingsSection {

    static final String SECTION = "audit";

    private final Environment env;
    private final ObjectProvider<RuntimeSettings> settings;

    AuditRetentionSettings(Environment env, ObjectProvider<RuntimeSettings> settings) {
        this.env = env;
        this.settings = settings;
    }

    int retentionDays() {
        return settings.getObject().values(SECTION).integer("retentionDays");
    }

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String title() {
        return "Audit retention";
    }

    @Override
    public String description() {
        return "How long audit records must be kept online. AI-SEP never deletes them; records past this period are archived "
                + "by the operator with deployment/audit-archive.sh (Administrator Manual). Default: aisep.audit.retention-days.";
    }

    @Override
    public int order() {
        return 60;
    }

    @Override
    public List<SettingField> fields() {
        return List.of(SettingField.integer("retentionDays", "Keep online for", env.getProperty("aisep.audit.retention-days", Integer.class, 0),
                0, 36_500, "days", "0 keeps every record online indefinitely."));
    }
}
