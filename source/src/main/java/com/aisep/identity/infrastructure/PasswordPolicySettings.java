package com.aisep.identity.infrastructure;

import com.aisep.identity.domain.PasswordPolicy;
import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Password and lockout policy (FR-AUTH-005, FR-AUTH-007), editable at runtime (FR-CFG-002) with
 * {@code aisep.security.*} as defaults. A changed minimum length applies to the next password set;
 * existing passwords stay valid.
 */
@Component
public class PasswordPolicySettings implements SettingsSection {

    static final String SECTION = "password-policy";

    private final SecurityProperties defaults;
    private final ObjectProvider<RuntimeSettings> settings;
    private final Set<String> commonPasswords;
    private volatile PasswordPolicy policy;

    PasswordPolicySettings(SecurityProperties defaults, ObjectProvider<RuntimeSettings> settings) {
        this.defaults = defaults;
        this.settings = settings;
        this.commonPasswords = IdentityConfig.loadCommonPasswords();
        this.policy = new PasswordPolicy(defaults.passwordMinLength(), commonPasswords);
    }

    private RuntimeSettings.Values values() {
        return settings.getObject().values(SECTION);
    }

    /** The policy for the current minimum length. */
    public PasswordPolicy policy() {
        int min = values().integer("minLength");
        PasswordPolicy current = policy;
        if (current.minLength() != min) {
            current = new PasswordPolicy(min, commonPasswords);
            policy = current;
        }
        return current;
    }

    public int maxFailedLogins() {
        return values().integer("maxFailedLogins");
    }

    public Duration lockDuration() {
        return Duration.ofMinutes(values().integer("lockMinutes"));
    }

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String title() {
        return "Password policy";
    }

    @Override
    public String description() {
        return "Rules for new passwords and the lock after failed sign-ins. Two-step verification enforcement is under Security. "
                + "Defaults come from aisep.security.";
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public List<SettingField> fields() {
        return List.of(
                SettingField.integer("minLength", "Minimum length", defaults.passwordMinLength(), 8, PasswordPolicy.MAX_LENGTH, "characters",
                        "Applies when a password is next set. Passwords on the bundled breached list and the username or e-mail are always refused."),
                SettingField.integer("maxFailedLogins", "Failed sign-ins before lock", defaults.maxFailedLogins(), 3, 50, "attempts",
                        "Consecutive wrong passwords that lock the account."),
                SettingField.integer("lockMinutes", "Lock duration", Math.max(1, defaults.lockDuration().toMinutes()), 1, 1440, "minutes",
                        "How long a locked account stays locked; an administrator can unlock it earlier."));
    }
}
