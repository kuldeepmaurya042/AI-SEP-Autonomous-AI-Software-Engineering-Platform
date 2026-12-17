package com.aisep.execution.infrastructure;

import com.aisep.platform.api.SettingsService;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The egress proxy image (the active registered image with purpose PROXY) and the admin's registry
 * allowlist (setting {@code execution.egress.allowlist}; default empty: nothing is reachable).
 */
@Component
public class EgressSettings {

    public static final String ALLOWLIST_SETTING = "execution.egress.allowlist";
    private static final Pattern HOST = Pattern.compile("^\\.?[a-z0-9]([a-z0-9-]{0,62})(\\.[a-z0-9]([a-z0-9-]{0,62}))*$");

    public record Proxy(String imageDigest, List<String> allowlist) {}

    private final JdbcExecutionStore store;
    private final SettingsService settings;
    private final JsonMapper json;

    EgressSettings(JdbcExecutionStore store, SettingsService settings, JsonMapper json) {
        this.store = store;
        this.settings = settings;
        this.json = json;
    }

    public Optional<Proxy> proxy() {
        return store.activeByPurpose("PROXY").map(i -> new Proxy(i.digest(), allowlist()));
    }

    public List<String> allowlist() {
        return settings.rawJson(ALLOWLIST_SETTING)
                .map(raw -> List.of(json.readValue(raw, String[].class)))
                .orElse(List.of());
    }

    /** Validates host names (a leading dot allows subdomains, as in Squid's dstdomain). */
    public static List<String> validate(List<String> hosts) {
        return hosts.stream().map(h -> h.trim().toLowerCase(java.util.Locale.ROOT)).filter(h -> !h.isEmpty())
                .peek(h -> {
                    if (!HOST.matcher(h).matches()) {
                        throw new com.aisep.shared.Errors.BadRequest("HOST_INVALID", "Not a host name: " + h);
                    }
                })
                .distinct().sorted().toList();
    }
}
