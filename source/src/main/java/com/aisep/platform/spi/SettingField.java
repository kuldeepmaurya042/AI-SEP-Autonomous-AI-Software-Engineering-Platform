package com.aisep.platform.spi;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One runtime-editable setting. Numbers are whole numbers in the stated unit (minutes, MB, ...),
 * so the stored JSON and the form stay simple. A {@code SECRET} is stored encrypted and never
 * returned; the form shows only whether one is set.
 *
 * @param defaultValue the value from {@code application.yml} or the built-in default; used while no
 *     override is stored
 */
public record SettingField(String name, String label, Type type, @Nullable Object defaultValue, @Nullable Long min,
        @Nullable Long max, @Nullable String unit, String help, List<String> options) {

    public enum Type { INTEGER, TEXT, EMAIL, SECRET, BOOLEAN, CHOICE }

    public SettingField {
        if (!name.matches("[a-z][a-zA-Z0-9]{0,40}")) {
            throw new IllegalArgumentException("invalid setting name " + name);
        }
        options = List.copyOf(options);
        if (type == Type.CHOICE && options.isEmpty()) {
            throw new IllegalArgumentException("a choice needs options: " + name);
        }
    }

    public static SettingField integer(String name, String label, long defaultValue, long min, long max, String unit, String help) {
        return new SettingField(name, label, Type.INTEGER, defaultValue, min, max, unit, help, List.of());
    }

    public static SettingField text(String name, String label, @Nullable String defaultValue, int maxLength, String help) {
        return new SettingField(name, label, Type.TEXT, defaultValue == null ? "" : defaultValue, 0L, (long) maxLength, null, help, List.of());
    }

    public static SettingField email(String name, String label, @Nullable String defaultValue, String help) {
        return new SettingField(name, label, Type.EMAIL, defaultValue == null ? "" : defaultValue, 0L, 254L, null, help, List.of());
    }

    public static SettingField secret(String name, String label, String help) {
        return new SettingField(name, label, Type.SECRET, null, 0L, 4096L, null, help, List.of());
    }

    public static SettingField bool(String name, String label, boolean defaultValue, String help) {
        return new SettingField(name, label, Type.BOOLEAN, defaultValue, null, null, null, help, List.of());
    }

    public static SettingField choice(String name, String label, String defaultValue, List<String> options, String help) {
        return new SettingField(name, label, Type.CHOICE, defaultValue, null, null, null, help, options);
    }
}
