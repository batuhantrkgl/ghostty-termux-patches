package com.termux.app.ghostty;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;

/**
 * Extended edge-case tests for {@link GhosttyConfig}.
 */
public class GhosttyConfigExtendedTest {

    @Test public void defaults_themeIsNull() { Assert.assertNull(new GhosttyConfig().getTheme()); }
    @Test public void defaults_fontFamilyIsNull() { Assert.assertNull(new GhosttyConfig().getFontFamily()); }
    @Test public void defaults_fontSize() { Assert.assertEquals(13.0f, new GhosttyConfig().getFontSize(), 0.001f); }
    @Test public void defaults_backgroundIsNull() { Assert.assertNull(new GhosttyConfig().getBackground()); }
    @Test public void defaults_foregroundIsNull() { Assert.assertNull(new GhosttyConfig().getForeground()); }
    @Test public void defaults_cursorColorIsNull() { Assert.assertNull(new GhosttyConfig().getCursorColor()); }
    @Test public void defaults_cursorStyleIsBlock() { Assert.assertEquals(GhosttyConfig.CursorStyle.BLOCK, new GhosttyConfig().getCursorStyle()); }
    @Test public void defaults_cursorBlinkIsNull() { Assert.assertNull(new GhosttyConfig().getCursorStyleBlink()); }
    @Test public void defaults_scrollbackLimit() { Assert.assertEquals(10000, new GhosttyConfig().getScrollbackLimit()); }
    @Test public void defaults_paddingZero() {
        GhosttyConfig cfg = new GhosttyConfig();
        Assert.assertEquals(0, cfg.getWindowPaddingX());
        Assert.assertEquals(0, cfg.getWindowPaddingY());
    }
    @Test public void defaults_opacityOne() { Assert.assertEquals(1.0f, new GhosttyConfig().getBackgroundOpacity(), 0.001f); }
    @Test public void defaults_copyOnSelectFalse() { Assert.assertFalse(new GhosttyConfig().isCopyOnSelect()); }

    @Test public void parse_emptyStringUsesDefaults() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("");
        Assert.assertEquals(GhosttyConfig.DEFAULT_FONT_SIZE, cfg.getFontSize(), 0.001f);
        Assert.assertEquals(GhosttyConfig.DEFAULT_SCROLLBACK_LIMIT, cfg.getScrollbackLimit());
    }
    @Test public void parse_commentsAndWhitespaceIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("   # comment\n\n  \t  \n# another\n");
        Assert.assertNull(cfg.getTheme());
        Assert.assertEquals(GhosttyConfig.DEFAULT_FONT_SIZE, cfg.getFontSize(), 0.001f);
    }
    @Test public void parse_lineWithoutEqualsIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("just-a-key\n=orphan\nfont-size = 14\n");
        Assert.assertEquals(14.0f, cfg.getFontSize(), 0.001f);
    }
    @Test public void parse_doubleQuotedThemeStripped() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("theme = \"TokyoNight\"\n");
        Assert.assertEquals("TokyoNight", cfg.getTheme());
    }
    @Test public void parse_singleQuotedFontFamilyStripped() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("font-family = 'Fira Code'\n");
        Assert.assertEquals("Fira Code", cfg.getFontFamily());
    }
    @Test public void parse_emptyThemeBecomesNull() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("theme = \n");
        Assert.assertNull(cfg.getTheme());
    }
    @Test public void parse_negativeFontSizeIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("font-size = -5\n");
        Assert.assertEquals(GhosttyConfig.DEFAULT_FONT_SIZE, cfg.getFontSize(), 0.001f);
    }
    @Test public void parse_zeroFontSizeIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("font-size = 0\n");
        Assert.assertEquals(GhosttyConfig.DEFAULT_FONT_SIZE, cfg.getFontSize(), 0.001f);
    }
    @Test public void parse_invalidFontSizeIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("font-size = notanumber\n");
        Assert.assertEquals(GhosttyConfig.DEFAULT_FONT_SIZE, cfg.getFontSize(), 0.001f);
    }
    @Test public void parse_invalidBackgroundColorIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("background = #zzzzzz\n");
        Assert.assertNull(cfg.getBackground());
    }
    @Test public void parse_bareHexColorAcceptedOrIgnoredGracefully() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("background = 112233\n");
        if (cfg.getBackground() != null) {
            Assert.assertEquals(Integer.valueOf(0xFF112233), cfg.getBackground());
        }
    }
    @Test public void parse_cursorBlinkFalse() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("cursor-style-blink = false\n");
        Assert.assertEquals(Boolean.FALSE, cfg.getCursorStyleBlink());
    }
    @Test public void parse_copyOnSelectTrue() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("copy-on-select = true\n");
        Assert.assertTrue(cfg.isCopyOnSelect());
    }
    @Test public void parse_copyOnSelectFalse() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("copy-on-select = false\n");
        Assert.assertFalse(cfg.isCopyOnSelect());
    }
    @Test public void parse_opacityZero() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("background-opacity = 0.0\n");
        Assert.assertEquals(0.0f, cfg.getBackgroundOpacity(), 0.001f);
    }
    @Test public void parse_opacityOne() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("background-opacity = 1.0\n");
        Assert.assertEquals(1.0f, cfg.getBackgroundOpacity(), 0.001f);
    }
    @Test public void parse_paletteOutOfRangeIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("palette = 256=#ff0000\npalette = -1=#00ff00\n");
        Assert.assertTrue(cfg.getPalette().isEmpty());
    }
    @Test public void parse_paletteMalformedIgnored() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("palette = 5\npalette = abc=#123456\n");
        Assert.assertTrue(cfg.getPalette().isEmpty());
    }
    @Test public void parse_lastValueWins() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("font-size = 12\nfont-size = 18\n");
        Assert.assertEquals(18.0f, cfg.getFontSize(), 0.001f);
    }
    @Test public void themeProvider_rejectsPathTraversal() throws IOException {
        GhosttyConfig.ThemeProvider provider = GhosttyConfig.createDefaultThemeProvider(null, null);
        Assert.assertNull(provider.loadTheme("../secret"));
        Assert.assertNull(provider.loadTheme("sub/theme"));
        Assert.assertNull(provider.loadTheme("sub\\theme"));
        Assert.assertNull(provider.loadTheme(""));
    }
    @Test public void themeResolution_nullAndEmpty() {
        Assert.assertNull(GhosttyConfig.resolveThemeName(null, true));
        Assert.assertNull(GhosttyConfig.resolveThemeName("", false));
    }
    @Test public void themeMerge_missingThemeKeepsMainConfig() throws IOException {
        GhosttyConfig.ThemeProvider empty = name -> null;
        GhosttyConfig cfg = GhosttyConfig.parse("theme = NonExistent\nbackground = #222222\n", empty, true);
        Assert.assertEquals(Integer.valueOf(0xFF222222), cfg.getBackground());
    }
}
