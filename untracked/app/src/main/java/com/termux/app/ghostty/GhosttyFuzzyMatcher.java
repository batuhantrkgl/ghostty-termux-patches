package com.termux.app.ghostty;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * Lightweight fuzzy subsequence matcher used by {@link GhosttyCommandPaletteDialog}.
 */
public final class GhosttyFuzzyMatcher {

    private GhosttyFuzzyMatcher() {}

    /**
     * Scores how well {@code query} matches {@code candidate}.
     *
     * @return non-negative score (higher is better), or {@code -1} when there is no match.
     */
    public static int score(@Nullable String query, @Nullable String candidate) {
        if (candidate == null) return -1;
        if (query == null || query.trim().isEmpty()) return 0;

        String q = query.trim().toLowerCase(Locale.ROOT);
        String c = candidate.toLowerCase(Locale.ROOT);

        if (c.equals(q)) return 1000 + q.length();
        if (c.startsWith(q)) return 500 + q.length();

        int containIdx = c.indexOf(q);
        if (containIdx >= 0) {
            int bonus = (containIdx == 0 || isBoundary(c.charAt(containIdx - 1))) ? 120 : 0;
            return 250 + bonus - containIdx;
        }

        int score = 0;
        int qi = 0;
        int prevMatch = -2;
        for (int ci = 0; ci < c.length() && qi < q.length(); ci++) {
            if (c.charAt(ci) == q.charAt(qi)) {
                score += 10;
                if (ci == prevMatch + 1) score += 15; // consecutive bonus
                if (ci == 0 || isBoundary(c.charAt(ci - 1))) score += 12; // word-boundary bonus
                prevMatch = ci;
                qi++;
            }
        }
        return (qi == q.length()) ? score : -1;
    }

    public static boolean matches(@Nullable String query, @Nullable String candidate) {
        return score(query, candidate) >= 0;
    }

    private static boolean isBoundary(char ch) {
        return ch == ' ' || ch == '-' || ch == '_' || ch == '/' || ch == '.' || ch == ':';
    }
}
