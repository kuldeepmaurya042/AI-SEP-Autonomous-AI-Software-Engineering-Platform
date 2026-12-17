package com.aisep.platform.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Effective values of the runtime-editable settings sections (FR-CFG-002, SDD 17.2): the stored
 * override when there is one, otherwise the field's default from {@code application.yml}. Reads are
 * cached and the cache is cleared on every change, so a change applies at the next read.
 */
public interface RuntimeSettings {

    /** Effective values of one section. */
    Values values(String section);

    /** Every registered section with its fields, effective values and version, for administration. */
    List<SectionView> describe();

    /**
     * Applies changes to one section. A value of {@code null} returns the field to its default; a
     * secret given as an empty string is removed; fields not named keep their current value.
     *
     * @throws com.aisep.shared.Errors.Conflict when {@code expectedVersion} is not the current one
     * @throws com.aisep.shared.Errors.BadRequest when a value is invalid
     */
    Change update(String section, Map<String, @Nullable Object> changes, long expectedVersion, @Nullable UUID actorId);

    interface Values {
        int integer(String field);

        String text(String field);

        boolean bool(String field);

        /** Decrypted secret, if one is set. */
        Optional<String> secret(String field);
    }

    /** A field as shown to administrators. Secrets carry no value, only {@code secretSet}. */
    record FieldView(String name, String label, String type, @Nullable Object value, @Nullable Object defaultValue,
            boolean overridden, boolean secretSet, @Nullable Long min, @Nullable Long max, @Nullable String unit, String help,
            List<String> options) {}

    record SectionView(String key, String title, String description, long version, @Nullable Instant updatedAt,
            @Nullable UUID updatedBy, List<FieldView> fields) {}

    /**
     * What an update changed, for the audit record. {@code before} and {@code after} hold non-secret
     * values only; changed secrets are listed in {@code secretsChanged}.
     */
    record Change(SectionView section, Map<String, @Nullable Object> before, Map<String, @Nullable Object> after,
            List<String> secretsChanged) {

        public boolean isEmpty() {
            return before.isEmpty() && secretsChanged.isEmpty();
        }
    }
}
