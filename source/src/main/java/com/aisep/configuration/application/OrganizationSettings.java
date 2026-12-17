package com.aisep.configuration.application;

import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The organization that owns this installation: the legal owner named in AI-SEP's licence notices
 * (FR-CFG-005, D-39). The default is {@code aisep.organization.legal-owner}; administrators change it
 * at runtime.
 */
@Component
public class OrganizationSettings implements SettingsSection {

    static final String SECTION = "organization";

    private final Environment env;
    private final ObjectProvider<RuntimeSettings> settings;

    OrganizationSettings(Environment env, ObjectProvider<RuntimeSettings> settings) {
        this.env = env;
        this.settings = settings;
    }

    /** The configured legal owner; empty while none is configured. */
    public String legalOwner() {
        return settings.getObject().values(SECTION).text("legalOwner");
    }

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String title() {
        return "Organization";
    }

    @Override
    public String description() {
        return "The organization operating this installation, named in AI-SEP's licence notice (About). The default comes from aisep.organization.legal-owner.";
    }

    @Override
    public int order() {
        return 5;
    }

    @Override
    public List<SettingField> fields() {
        return List.of(SettingField.text("legalOwner", "Legal owner", env.getProperty("aisep.organization.legal-owner", ""), 200,
                "Full legal name of the company or person that owns this AI-SEP installation."));
    }
}
