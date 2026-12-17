package com.aisep.platform.infrastructure.settings;

import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import com.aisep.shared.Errors;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link RuntimeSettings} over {@code platform_settings}: each section is one row with key
 * {@code runtime.<section>}, a JSON object of overrides and an optimistic version (DATA-04). Secrets
 * are encrypted with {@link CredentialCipher} bound to the section and field.
 */
@Service
class RuntimeSettingsRegistry implements RuntimeSettings {

    static final String KEY_PREFIX = "runtime.";
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,189}$");
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

    private final Map<String, SettingsSection> sections = new LinkedHashMap<>();
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final CredentialCipher cipher;
    private final Map<String, Stored> cache = new ConcurrentHashMap<>();

    private record Stored(Map<String, Object> overrides, long version, @Nullable Instant updatedAt, @Nullable UUID updatedBy) {}

    RuntimeSettingsRegistry(List<SettingsSection> sectionBeans, JdbcClient jdbc, JsonMapper json, CredentialCipher cipher) {
        this.jdbc = jdbc;
        this.json = json;
        this.cipher = cipher;
        sectionBeans.stream().sorted(Comparator.comparingInt(SettingsSection::order).thenComparing(SettingsSection::key))
                .forEach(s -> {
                    if (!s.key().matches("[a-z][a-z0-9-]{0,40}") || sections.putIfAbsent(s.key(), s) != null) {
                        throw new IllegalStateException("invalid or duplicate settings section " + s.key());
                    }
                });
    }

    @Override
    public Values values(String section) {
        SettingsSection s = section(section);
        return new EffectiveValues(s, stored(section).overrides());
    }

    @Override
    public List<SectionView> describe() {
        return sections.values().stream().map(s -> view(s, stored(s.key()))).toList();
    }

    @Override
    @Transactional
    public Change update(String section, Map<String, @Nullable Object> changes, long expectedVersion, @Nullable UUID actorId) {
        SettingsSection s = section(section);
        Stored current = load(section);
        if (current.version() != expectedVersion) {
            throw new Errors.Conflict("STALE_VERSION", s.title() + " was changed by someone else (now version "
                    + current.version() + "). Reload and try again.");
        }
        Map<String, SettingField> fields = new LinkedHashMap<>();
        s.fields().forEach(f -> fields.put(f.name(), f));
        Map<String, Object> next = new LinkedHashMap<>(current.overrides());
        Map<String, @Nullable Object> before = new LinkedHashMap<>();
        Map<String, @Nullable Object> after = new LinkedHashMap<>();
        List<String> secretsChanged = new ArrayList<>();
        for (Map.Entry<String, @Nullable Object> e : changes.entrySet()) {
            SettingField f = fields.get(e.getKey());
            if (f == null) {
                throw new Errors.BadRequest("UNKNOWN_SETTING", s.title() + " has no setting '" + e.getKey() + "'.");
            }
            Object raw = e.getValue();
            if (f.type() == SettingField.Type.SECRET) {
                boolean had = next.containsKey(f.name());
                if (raw == null || raw.toString().isEmpty()) {
                    if (had) {
                        next.remove(f.name());
                        secretsChanged.add(f.name());
                    }
                } else {
                    String plain = raw.toString();
                    if (plain.length() > Objects.requireNonNull(f.max())) {
                        throw new Errors.BadRequest("INVALID_SETTING", f.label() + " is too long.");
                    }
                    next.put(f.name(), cipher.encrypt(plain, context(section, f.name())));
                    secretsChanged.add(f.name());
                }
                continue;
            }
            Object old = effective(f, current.overrides());
            if (raw == null) {
                next.remove(f.name());
            } else {
                next.put(f.name(), normalize(f, raw));
            }
            Object now = effective(f, next);
            if (!Objects.equals(old, now)) {
                before.put(f.name(), old);
                after.put(f.name(), now);
            }
        }
        s.validate(new EffectiveValues(s, next));
        if (before.isEmpty() && secretsChanged.isEmpty() && next.equals(current.overrides())) {
            return new Change(view(s, current), Map.of(), Map.of(), List.of());
        }
        Instant at = Instant.now();
        int rows;
        if (current.version() == 0) {
            rows = jdbc.sql("""
                    INSERT INTO platform_settings (key, value, updated_by, updated_at, version)
                    VALUES (:key, CAST(:value AS jsonb), :actor, :at, 1) ON CONFLICT (key) DO NOTHING
                    """).param("key", KEY_PREFIX + section).param("value", json.writeValueAsString(next))
                    .param("actor", actorId).param("at", Timestamp.from(at)).update();
        } else {
            rows = jdbc.sql("""
                    UPDATE platform_settings SET value = CAST(:value AS jsonb), updated_by = :actor, updated_at = :at,
                           version = version + 1
                     WHERE key = :key AND version = :v
                    """).param("key", KEY_PREFIX + section).param("value", json.writeValueAsString(next))
                    .param("actor", actorId).param("at", Timestamp.from(at)).param("v", current.version()).update();
        }
        if (rows != 1) {
            cache.remove(section);
            throw new Errors.Conflict("STALE_VERSION", s.title() + " was changed by someone else. Reload and try again.");
        }
        Stored saved = new Stored(Map.copyOf(next), current.version() + 1, at, actorId);
        cache.put(section, saved);
        return new Change(view(s, saved), before, after, List.copyOf(secretsChanged));
    }

    /** Forgets cached values, so changes made directly in the database are read again. */
    void evictAll() {
        cache.clear();
    }

    private SettingsSection section(String key) {
        SettingsSection s = sections.get(key);
        if (s == null) {
            throw new Errors.NotFound("Settings section " + key);
        }
        return s;
    }

    private Stored stored(String section) {
        return cache.computeIfAbsent(section, this::load);
    }

    private Stored load(String section) {
        return jdbc.sql("SELECT value::text AS v, version, updated_at, updated_by FROM platform_settings WHERE key = :key")
                .param("key", KEY_PREFIX + section)
                .query((rs, i) -> new Stored(Map.copyOf(json.readValue(rs.getString("v"), MAP)), rs.getLong("version"),
                        rs.getTimestamp("updated_at").toInstant(), rs.getObject("updated_by", UUID.class)))
                .optional().orElse(new Stored(Map.of(), 0, null, null));
    }

    private SectionView view(SettingsSection s, Stored stored) {
        List<FieldView> fields = s.fields().stream().map(f -> {
            boolean secret = f.type() == SettingField.Type.SECRET;
            boolean overridden = stored.overrides().containsKey(f.name());
            return new FieldView(f.name(), f.label(), f.type().name(), secret ? null : effective(f, stored.overrides()),
                    secret ? null : f.defaultValue(), overridden, secret && overridden, f.min(), f.max(), f.unit(), f.help(),
                    f.options());
        }).toList();
        return new SectionView(s.key(), s.title(), s.description(), stored.version(), stored.updatedAt(), stored.updatedBy(), fields);
    }

    private static @Nullable Object effective(SettingField f, Map<String, Object> overrides) {
        Object v = overrides.get(f.name());
        Object value = v != null ? v : f.defaultValue();
        // JSON numbers come back as Integer or Long; compare and return them as Long.
        return value instanceof Number n && f.type() == SettingField.Type.INTEGER ? Long.valueOf(n.longValue()) : value;
    }

    private static Object normalize(SettingField f, Object raw) {
        return switch (f.type()) {
            case INTEGER -> {
                long v;
                if (raw instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
                    v = n.longValue();
                } else if (raw instanceof String str && str.matches("-?\\d{1,18}")) {
                    v = Long.parseLong(str);
                } else {
                    throw new Errors.BadRequest("INVALID_SETTING", f.label() + " must be a whole number.");
                }
                if ((f.min() != null && v < f.min()) || (f.max() != null && v > f.max())) {
                    throw new Errors.BadRequest("INVALID_SETTING", f.label() + " must be between " + f.min() + " and " + f.max()
                            + (f.unit() == null ? "" : " " + f.unit()) + ".");
                }
                yield v;
            }
            case BOOLEAN -> {
                if (raw instanceof Boolean b) {
                    yield b;
                }
                throw new Errors.BadRequest("INVALID_SETTING", f.label() + " must be true or false.");
            }
            case CHOICE -> {
                String v = raw.toString();
                if (!f.options().contains(v)) {
                    throw new Errors.BadRequest("INVALID_SETTING", f.label() + " must be one of " + String.join(", ", f.options()) + ".");
                }
                yield v;
            }
            case TEXT, EMAIL -> {
                if (!(raw instanceof String str)) {
                    throw new Errors.BadRequest("INVALID_SETTING", f.label() + " must be text.");
                }
                String v = str.strip();
                if (v.length() > Objects.requireNonNull(f.max()) || v.chars().anyMatch(c -> c < 0x20)) {
                    throw new Errors.BadRequest("INVALID_SETTING", f.label() + " must be at most " + f.max()
                            + " characters on one line.");
                }
                if (f.type() == SettingField.Type.EMAIL && !v.isEmpty() && !EMAIL.matcher(v).matches()) {
                    throw new Errors.BadRequest("INVALID_SETTING", f.label() + " must be an e-mail address.");
                }
                yield v;
            }
            case SECRET -> throw new IllegalStateException("secrets are handled separately");
        };
    }

    private static String context(String section, String field) {
        return "platform_settings:" + KEY_PREFIX + section + ":" + field;
    }

    private final class EffectiveValues implements Values {

        private final SettingsSection section;
        private final Map<String, SettingField> fields = new HashMap<>();
        private final Map<String, Object> overrides;

        EffectiveValues(SettingsSection section, Map<String, Object> overrides) {
            this.section = section;
            this.overrides = overrides;
            section.fields().forEach(f -> fields.put(f.name(), f));
        }

        private SettingField field(String name, SettingField.Type... types) {
            SettingField f = fields.get(name);
            if (f == null || !List.of(types).contains(f.type())) {
                throw new IllegalArgumentException(section.key() + " has no field " + name + " of type " + List.of(types));
            }
            return f;
        }

        @Override
        public int integer(String name) {
            Object v = effective(field(name, SettingField.Type.INTEGER), overrides);
            return v == null ? 0 : Math.toIntExact(((Number) v).longValue());
        }

        @Override
        public String text(String name) {
            Object v = effective(field(name, SettingField.Type.TEXT, SettingField.Type.EMAIL, SettingField.Type.CHOICE), overrides);
            return v == null ? "" : v.toString();
        }

        @Override
        public boolean bool(String name) {
            return Boolean.TRUE.equals(effective(field(name, SettingField.Type.BOOLEAN), overrides));
        }

        @Override
        public Optional<String> secret(String name) {
            field(name, SettingField.Type.SECRET);
            Object sealed = overrides.get(name);
            return sealed == null ? Optional.empty() : Optional.of(cipher.decrypt(sealed.toString(), context(section.key(), name)));
        }
    }
}
