package com.termux.app.ghostty;

import org.junit.Assert;
import org.junit.Test;

public class GhosttyFuzzyMatcherTest {

    @Test public void emptyQuery_matchesEverythingWithZeroScore() {
        Assert.assertEquals(0, GhosttyFuzzyMatcher.score("", "TokyoNight"));
        Assert.assertEquals(0, GhosttyFuzzyMatcher.score(null, "TokyoNight"));
    }

    @Test public void exactMatch_beatsPrefixAndSubstring() {
        int exact = GhosttyFuzzyMatcher.score("nord", "Nord");
        int prefix = GhosttyFuzzyMatcher.score("nord", "Nord Light");
        int sub = GhosttyFuzzyMatcher.score("nord", "My Nord Theme");
        Assert.assertTrue(exact > prefix);
        Assert.assertTrue(prefix > sub);
    }

    @Test public void subsequence_matchesAcrossWordBoundaries() {
        Assert.assertTrue(GhosttyFuzzyMatcher.matches("cm", "Catppuccin Mocha"));
        Assert.assertTrue(GhosttyFuzzyMatcher.matches("gs", "Ghostty Settings"));
        Assert.assertTrue(GhosttyFuzzyMatcher.matches("fit", "Find in Terminal"));
    }

    @Test public void nonMatch_returnsNegativeOne() {
        Assert.assertEquals(-1, GhosttyFuzzyMatcher.score("zzz", "Dracula"));
        Assert.assertFalse(GhosttyFuzzyMatcher.matches("xyz", "Nord"));
        Assert.assertEquals(-1, GhosttyFuzzyMatcher.score("a", null));
    }
}
