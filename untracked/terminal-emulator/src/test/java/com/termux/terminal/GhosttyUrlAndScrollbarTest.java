package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for {@link GhosttyTerminalBackend#extractUrlAtColumn}.
 */
public class GhosttyUrlAndScrollbarTest {

    @Test
    public void extractUrl_plainHttps() {
        String line = "open https://github.com/batuhantrkgl/ghostty-termux-patches now";
        Assert.assertEquals("https://github.com/batuhantrkgl/ghostty-termux-patches",
            GhosttyTerminalBackend.extractUrlAtColumn(line, 10));
    }

    @Test
    public void extractUrl_plainHttp() {
        String line = "http://localhost:8080/api/v1";
        Assert.assertEquals("http://localhost:8080/api/v1",
            GhosttyTerminalBackend.extractUrlAtColumn(line, 0));
    }

    @Test
    public void extractUrl_trimsTrailingPunctuationAndBrackets() {
        String line = "See (https://example.com/docs?a=1).";
        Assert.assertEquals("https://example.com/docs?a=1",
            GhosttyTerminalBackend.extractUrlAtColumn(line, 12));
    }

    @Test
    public void extractUrl_angleBrackets() {
        String line = "<https://buildkite.com/batuhantrkgl/ghostty-termux>";
        Assert.assertEquals("https://buildkite.com/batuhantrkgl/ghostty-termux",
            GhosttyTerminalBackend.extractUrlAtColumn(line, 15));
    }

    @Test
    public void extractUrl_returnsNullOnWhitespaceOrPlainWord() {
        String line = "hello https://example.com world";
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn(line, 2));
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn(line, 5));
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn(line, 28));
    }

    @Test
    public void extractUrl_returnsNullOnBareSchemeOrBounds() {
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn("https://", 2));
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn("http://", 2));
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn(null, 0));
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn("https://a.co", -1));
        Assert.assertNull(GhosttyTerminalBackend.extractUrlAtColumn("https://a.co", 99));
    }
}
