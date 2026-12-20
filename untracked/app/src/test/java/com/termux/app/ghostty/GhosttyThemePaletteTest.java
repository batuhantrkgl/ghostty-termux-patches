package com.termux.app.ghostty;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;

public class GhosttyThemePaletteTest {

    @Test public void isLightColor_detectsWhiteAsLight() {
        Assert.assertTrue(GhosttyThemePalette.isLightColor(0xFFFFFFFF));
        Assert.assertTrue(GhosttyThemePalette.isLightColor(0xFFEFF1F5)); // Catppuccin Latte
    }

    @Test public void isLightColor_detectsDarkThemesAsDark() {
        Assert.assertFalse(GhosttyThemePalette.isLightColor(0xFF000000));
        Assert.assertFalse(GhosttyThemePalette.isLightColor(0xFF1E1E2E)); // Catppuccin Mocha
        Assert.assertFalse(GhosttyThemePalette.isLightColor(0xFF282C34)); // One Dark
    }

    @Test public void blend_endpoints() {
        Assert.assertEquals(0xFF102030, GhosttyThemePalette.blend(0xFF102030, 0xFFFFFFFF, 0f));
        Assert.assertEquals(0xFFFFFFFF, GhosttyThemePalette.blend(0xFF102030, 0xFFFFFFFF, 1f));
    }

    @Test public void fromConfig_nullUsesDefaults() {
        GhosttyThemePalette p = GhosttyThemePalette.fromConfig(null);
        Assert.assertEquals(GhosttyConfig.DEFAULT_BACKGROUND, p.background);
        Assert.assertEquals(GhosttyConfig.DEFAULT_FOREGROUND, p.text);
        Assert.assertFalse(p.isLight);
    }

    @Test public void fromConfig_lightThemeSetsLightFlag() throws IOException {
        GhosttyConfig cfg = GhosttyConfig.parse("background = #eff1f5\nforeground = #4c4f69\npalette = 4=#1e66f5\n");
        GhosttyThemePalette p = GhosttyThemePalette.fromConfig(cfg);
        Assert.assertTrue(p.isLight);
        Assert.assertEquals(0xFF1E66F5, p.accent);
    }
}
