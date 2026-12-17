package com.aisep.securitytesting.domain;

import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** A STRIDE threat model: threats per component, stored as structured data (SDD 11.3). */
public record ThreatModel(List<Component> components) {

    public enum Stride { SPOOFING, TAMPERING, REPUDIATION, INFORMATION_DISCLOSURE, DENIAL_OF_SERVICE, ELEVATION_OF_PRIVILEGE }

    public enum Treatment { OPEN, PLANNED, MITIGATED, ACCEPTED }

    public record Threat(@Size(max = 64) String category, @Size(max = 100_000) String threat, @Nullable @Size(max = 100_000) String mitigation, @Size(max = 64) String status,
            @Nullable @Size(max = 500) List<String> requirementKeys, @Nullable @Size(max = 500) List<String> findingKeys) {}

    public record Component(@Size(max = 300) String name, @Nullable @Size(max = 100_000) String description, @Nullable @Size(max = 200) List<String> trustBoundaries,
            @Size(max = 200) List<@jakarta.validation.Valid Threat> threats) {}

    /**
     * Every problem, so the author can fix them in one go: unknown STRIDE category or treatment, empty
     * texts, duplicate components, requirement keys outside the baseline.
     */
    public List<String> problems(Set<String> baselineKeys) {
        List<String> out = new ArrayList<>();
        if (components == null || components.isEmpty()) {
            out.add("the model needs at least one component");
            return out;
        }
        Set<String> names = new HashSet<>();
        EnumSet<Stride> covered = EnumSet.noneOf(Stride.class);
        for (Component c : components) {
            String n = c.name() == null ? "" : c.name().strip();
            if (n.isEmpty() || n.length() > 200) {
                out.add("a component needs a name of 1 to 200 characters");
                continue;
            }
            if (!names.add(n.toLowerCase(java.util.Locale.ROOT))) {
                out.add("component '" + n + "' appears twice");
            }
            if (c.threats() == null || c.threats().isEmpty()) {
                out.add(n + ": list its threats (or state none with a reason as an ACCEPTED threat)");
                continue;
            }
            for (Threat t : c.threats()) {
                Stride s = null;
                try {
                    s = Stride.valueOf(t.category() == null ? "" : t.category().strip().toUpperCase(java.util.Locale.ROOT));
                    covered.add(s);
                } catch (IllegalArgumentException e) {
                    out.add(n + ": '" + t.category() + "' is not a STRIDE category " + List.of(Stride.values()));
                }
                try {
                    Treatment.valueOf(t.status() == null ? "" : t.status().strip().toUpperCase(java.util.Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    out.add(n + ": the status must be one of " + List.of(Treatment.values()));
                }
                if (t.threat() == null || t.threat().isBlank() || t.threat().length() > 2000) {
                    out.add(n + (s == null ? "" : " " + s) + ": describe the threat (1 to 2000 characters)");
                }
                if ("MITIGATED".equalsIgnoreCase(t.status()) && (t.mitigation() == null || t.mitigation().isBlank())) {
                    out.add(n + (s == null ? "" : " " + s) + ": a MITIGATED threat names its mitigation");
                }
                for (String k : t.requirementKeys() == null ? List.<String>of() : t.requirementKeys()) {
                    if (!baselineKeys.contains(k)) {
                        out.add(n + ": " + k + " is not a requirement of the approved baseline");
                    }
                }
            }
        }
        return out;
    }
}
