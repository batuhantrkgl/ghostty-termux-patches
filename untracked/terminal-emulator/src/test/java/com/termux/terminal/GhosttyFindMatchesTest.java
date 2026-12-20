package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class GhosttyFindMatchesTest {

    @Test public void findMatches_caseInsensitiveMultiLine() {
        String text = "Hello World\nERROR: failed\nerror: retry\nall good";
        List<GhosttyTerminalBackend.SearchMatch> hits = GhosttyTerminalBackend.findMatches(text, "error");
        Assert.assertEquals(2, hits.size());
        Assert.assertEquals(1, hits.get(0).row);
        Assert.assertEquals(0, hits.get(0).col);
        Assert.assertEquals(2, hits.get(1).row);
    }

    @Test public void findMatches_multipleOnSameLine() {
        List<GhosttyTerminalBackend.SearchMatch> hits = GhosttyTerminalBackend.findMatches("foo bar foo baz foo", "foo");
        Assert.assertEquals(3, hits.size());
        Assert.assertEquals(0, hits.get(0).col);
        Assert.assertEquals(8, hits.get(1).col);
        Assert.assertEquals(16, hits.get(2).col);
    }

    @Test public void findMatches_emptyOrNullReturnsEmpty() {
        Assert.assertTrue(GhosttyTerminalBackend.findMatches("", "foo").isEmpty());
        Assert.assertTrue(GhosttyTerminalBackend.findMatches("foo", "").isEmpty());
        Assert.assertTrue(GhosttyTerminalBackend.findMatches(null, "foo").isEmpty());
    }
}
