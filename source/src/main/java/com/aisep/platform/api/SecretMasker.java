package com.aisep.platform.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks secrets in text that is about to be logged or sent to an AI provider (SEC-23).
 *
 * <p>It masks two things: values registered at runtime or found in {@code AISEP_*} secret
 * environment variables, and well-known credential formats. It is static because the logging
 * system uses it before the Spring context exists.
 */
public final class SecretMasker {

    public static final String MASK = "****";
    private static final int MIN_SECRET_LENGTH = 8;

    private record Rule(Pattern pattern, boolean keepPrefixGroup) {}

    private static final List<Rule> RULES =
            List.of(
                    new Rule(Pattern.compile("sk-ant-[A-Za-z0-9_\\-]{10,}"), false),
                    new Rule(Pattern.compile("gh[pousr]_[A-Za-z0-9]{20,}"), false),
                    new Rule(Pattern.compile("github_pat_[A-Za-z0-9_]{20,}"), false),
                    new Rule(Pattern.compile("glpat-[A-Za-z0-9_\\-]{16,}"), false),
                    new Rule(Pattern.compile("AKIA[0-9A-Z]{16}"), false),
                    new Rule(
                            Pattern.compile(
                                    "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----"),
                            false),
                    new Rule(Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=\\-]{12,}"), true),
                    new Rule(
                            Pattern.compile(
                                    "(?i)((?:password|passwd|pwd|secret|token|api[_-]?key)\\s*[=:]\\s*)[^\\s,;\"'&]+"),
                            true));

    private static final Set<String> KNOWN_SECRETS = ConcurrentHashMap.newKeySet();

    static {
        registerFromEnvironment(System.getenv());
    }

    private SecretMasker() {}

    /** Registers a secret value so it is masked wherever it appears. Short values are ignored. */
    public static void register(String secret) {
        if (secret.length() >= MIN_SECRET_LENGTH) {
            KNOWN_SECRETS.add(secret);
        }
    }

    /** Registers values of {@code AISEP_*} variables whose names mark them as secrets. */
    static void registerFromEnvironment(Map<String, String> environment) {
        environment.forEach(
                (name, value) -> {
                    String upper = name.toUpperCase(Locale.ROOT);
                    boolean secretName =
                            upper.startsWith("AISEP_")
                                    && (upper.contains("PASSWORD")
                                            || upper.contains("KEY")
                                            || upper.contains("SECRET")
                                            || upper.contains("TOKEN"));
                    if (secretName && value != null) {
                        register(value);
                        for (String part : value.split("[,:]")) {
                            register(part);
                        }
                    }
                });
    }

    public static String mask(String text) {
        if (text.isEmpty()) {
            return text;
        }
        String result = text;
        List<String> known = new ArrayList<>(KNOWN_SECRETS);
        known.sort(Comparator.comparingInt(String::length).reversed());
        for (String secret : known) {
            result = result.replace(secret, MASK);
        }
        for (Rule rule : RULES) {
            Matcher matcher = rule.pattern().matcher(result);
            String replacement = rule.keepPrefixGroup() ? "$1" + MASK : Matcher.quoteReplacement(MASK);
            result = matcher.replaceAll(replacement);
        }
        return result;
    }
}
