package com.aisep.requirements.domain;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Finds questions that ask the same thing (FR-REQ-025). Texts are normalised (case, accents,
 * punctuation, common function words, simple plural and verb endings) and compared by the overlap of
 * their word sets; at {@link #THRESHOLD} or more they are treated as equivalent. This is a
 * deterministic heuristic: the Analyst is also told the existing questions and asked not to repeat
 * them, and the user can see and follow every duplicate link.
 */
public final class QuestionSimilarity {

    public static final double THRESHOLD = 0.75;

    private static final Set<String> STOP = Set.of("a", "an", "the", "is", "are", "be", "will", "shall", "should",
            "would", "could", "can", "do", "does", "did", "of", "for", "to", "in", "on", "at", "by", "with", "and", "or",
            "what", "which", "who", "whom", "how", "when", "where", "why", "there", "any", "it", "its", "this", "that",
            "these", "those", "we", "you", "your", "our", "system", "please", "need", "needs", "required", "must");

    /** Words that ask for the same thing. */
    private static final java.util.Map<String, String> SYNONYMS = java.util.Map.of("many", "number", "much", "number",
            "count", "number", "amount", "number", "quantity", "number", "maximum", "max", "minimum", "min");

    private QuestionSimilarity() {}

    public static Set<String> tokens(String text) {
        String plain = Normalizer.normalize(text, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
        Set<String> tokens = new HashSet<>();
        for (String w : plain.split(" ")) {
            if (w.isEmpty() || STOP.contains(w)) {
                continue;
            }
            tokens.add(stem(SYNONYMS.getOrDefault(w, w)));
        }
        return tokens;
    }

    static String stem(String w) {
        String s = w;
        if (s.length() > 5 && s.endsWith("ing")) {
            s = s.substring(0, s.length() - 3);
        } else if (s.length() > 3 && s.endsWith("ed")) {
            s = s.substring(0, s.length() - 2);
        } else if (s.length() > 4 && s.endsWith("ies")) {
            s = s.substring(0, s.length() - 3) + "y";
        } else if (s.length() > 3 && s.endsWith("s") && !s.endsWith("ss")) {
            s = s.substring(0, s.length() - 1);
        }
        // "use", "used" and "uses" meet at "us"; a trailing e carries no meaning here.
        return s.length() > 2 && s.endsWith("e") ? s.substring(0, s.length() - 1) : s;
    }

    /** Jaccard similarity of the normalised word sets, 0..1. */
    public static double similarity(String a, String b) {
        Set<String> x = tokens(a);
        Set<String> y = tokens(b);
        if (x.isEmpty() && y.isEmpty()) {
            return 1;
        }
        Set<String> inter = new HashSet<>(x);
        inter.retainAll(y);
        Set<String> union = new HashSet<>(x);
        union.addAll(y);
        return (double) inter.size() / union.size();
    }

    public static boolean equivalent(String a, String b) {
        return similarity(a, b) >= THRESHOLD;
    }
}
