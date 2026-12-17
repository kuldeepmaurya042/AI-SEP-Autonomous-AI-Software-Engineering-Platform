package com.aisep.testing.domain;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tag convention that maps test results in reports to test cases (SDD 11.1): a test whose name
 * contains {@code AISEP-TC-0001} (with or without a leading {@code @} or brackets) reports case
 * {@code TC-0001}.
 */
public final class CaseTags {

    private static final Pattern TAG = Pattern.compile("AISEP-(TC-\\d{4,6})");
    public static final Pattern CASE_KEY = Pattern.compile("TC-\\d{4,6}");

    private CaseTags() {}

    /** Case keys named in {@code text}, in order of appearance. */
    public static Set<String> caseKeys(String text) {
        Set<String> keys = new LinkedHashSet<>();
        Matcher m = TAG.matcher(text);
        while (m.find()) {
            keys.add(m.group(1));
        }
        return keys;
    }

    public static String tagOf(String caseKey) {
        return "AISEP-" + caseKey;
    }
}
