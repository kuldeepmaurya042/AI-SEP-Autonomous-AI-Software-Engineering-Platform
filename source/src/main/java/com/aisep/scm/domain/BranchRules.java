package com.aisep.scm.domain;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Branch naming and protection (FR-SCM-010, -011). Feature branches carry the configured prefix;
 * the default branch, the configured patterns and branches the provider reports as protected are
 * protected, and pushing to them needs a destructive-operation authorization.
 */
public final class BranchRules {

    // Git ref name rules (git check-ref-format), restricted to a portable subset.
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._\\-/]{1,200}");

    private final String featurePrefix;
    private final List<String> protectedPatterns;

    public BranchRules(String featurePrefix, List<String> protectedPatterns) {
        this.featurePrefix = featurePrefix;
        this.protectedPatterns = List.copyOf(protectedPatterns);
    }

    public String featurePrefix() {
        return featurePrefix;
    }

    /** Throws when {@code name} is not a safe branch name. */
    public static String requireValid(String name) {
        String n = name == null ? "" : name.trim();
        if (!VALID.matcher(n).matches() || n.startsWith("/") || n.endsWith("/") || n.endsWith(".") || n.contains("..")
                || n.contains("//") || n.contains("/.") || n.startsWith(".") || n.startsWith("-") || n.endsWith(".lock")
                || n.equals("HEAD")) {
            throw new ScmErrors.UnsafeContent("INVALID_BRANCH", "\"" + n + "\" is not a valid branch name.");
        }
        return n;
    }

    public boolean isFeatureBranch(String name) {
        return name.startsWith(featurePrefix) && name.length() > featurePrefix.length();
    }

    /** Protected by configuration or as the default branch; provider protection is checked separately. */
    public boolean isProtected(String name, String defaultBranch) {
        if (name.equals(defaultBranch)) {
            return true;
        }
        for (String p : protectedPatterns) {
            if (p.endsWith("/*") ? name.startsWith(p.substring(0, p.length() - 1)) : name.equals(p)) {
                return true;
            }
        }
        return false;
    }

    /** A feature branch name from free text, e.g. "Add login" → "aisep/add-login". */
    public String featureBranchFor(String title) {
        String slug = title.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        if (slug.length() > 60) {
            slug = slug.substring(0, 60).replaceAll("-+$", "");
        }
        return featurePrefix + (slug.isEmpty() ? "work" : slug);
    }
}
