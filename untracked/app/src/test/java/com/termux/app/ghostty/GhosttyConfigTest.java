package com.termux.app.ghostty;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class GhosttyConfigTest {

    @Rule
    public TemporaryFolder mTempFolder = new TemporaryFolder();

    @Test
    public void testParseAllSupportedKeys() throws IOException {
        String configText =
            "# Ghostty config comment\n" +
            "\n" +
            "theme = \"Catppuccin Mocha\"\n" +
            "font-family = \"JetBrains Mono\"\n" +
            "font-size = 15.5\n" +
            "background = #1e1e2e\n" +
            "foreground = #cdd6f4\n" +
            "cursor-color = #f5e0dc\n" +
            "cursor-style = bar\n" +
            "cursor-style-blink = true\n" +
            "selection-background = #585b70\n" +
            "selection-foreground = #ffffff\n" +
            "palette = 0=#45475a\n" +
            "palette = 15=#a6adc8\n" +
            "palette = 255=#123456\n" +
            "scrollback-limit = 25000\n" +
            "window-padding-x = 8\n" +
            "window-padding-y = 12\n" +
            "background-opacity = 0.85\n" +
            "copy-on-select = clipboard\n" +
            "unknown-key = some-value\n";

        GhosttyConfig config = GhosttyConfig.parse(configText);

        Assert.assertEquals("Catppuccin Mocha", config.getTheme());
        Assert.assertEquals("JetBrains Mono", config.getFontFamily());
        Assert.assertEquals(15.5f, config.getFontSize(), 0.001f);
        Assert.assertEquals(Integer.valueOf(0xFF1e1e2e), config.getBackground());
        Assert.assertEquals(Integer.valueOf(0xFFcdd6f4), config.getForeground());
        Assert.assertEquals(Integer.valueOf(0xFFf5e0dc), config.getCursorColor());
        Assert.assertEquals(GhosttyConfig.CursorStyle.BAR, config.getCursorStyle());
        Assert.assertEquals(Boolean.TRUE, config.getCursorStyleBlink());
        Assert.assertEquals(Integer.valueOf(0xFF585b70), config.getSelectionBackground());
        Assert.assertEquals(Integer.valueOf(0xFFffffff), config.getSelectionForeground());
        Assert.assertEquals(Integer.valueOf(0xFF45475a), config.getPaletteColor(0));
        Assert.assertEquals(Integer.valueOf(0xFFa6adc8), config.getPaletteColor(15));
        Assert.assertEquals(Integer.valueOf(0xFF123456), config.getPaletteColor(255));
        Assert.assertEquals(25000, config.getScrollbackLimit());
        Assert.assertEquals(8, config.getWindowPaddingX());
        Assert.assertEquals(12, config.getWindowPaddingY());
        Assert.assertEquals(0.85f, config.getBackgroundOpacity(), 0.001f);
        Assert.assertTrue(config.isCopyOnSelect());
    }

    @Test
    public void testCursorStylesAndOpacityClamping() throws IOException {
        GhosttyConfig underline = GhosttyConfig.parse("cursor-style = underline\nbackground-opacity = 1.5\n");
        Assert.assertEquals(GhosttyConfig.CursorStyle.UNDERLINE, underline.getCursorStyle());
        Assert.assertEquals(1.0f, underline.getBackgroundOpacity(), 0.001f);

        GhosttyConfig block = GhosttyConfig.parse("cursor-style = block\nbackground-opacity = -0.2\n");
        Assert.assertEquals(GhosttyConfig.CursorStyle.BLOCK, block.getCursorStyle());
        Assert.assertEquals(0.0f, block.getBackgroundOpacity(), 0.001f);
    }

    @Test
    public void testThemeResolutionDarkAndLight() {
        String spec = "dark:Catppuccin Mocha,light:Catppuccin Latte";
        Assert.assertEquals("Catppuccin Mocha", GhosttyConfig.resolveThemeName(spec, true));
        Assert.assertEquals("Catppuccin Latte", GhosttyConfig.resolveThemeName(spec, false));
        Assert.assertEquals("Dracula", GhosttyConfig.resolveThemeName("Dracula", true));
        Assert.assertNull(GhosttyConfig.resolveThemeName("   ", true));
    }

    @Test
    public void testThemeMergeWithExplicitOverrides() throws IOException {
        GhosttyConfig.ThemeProvider provider = name -> {
            if ("Dracula".equals(name)) {
                return "background = #282a36\nforeground = #f8f8f2\npalette = 1=#ff5555\n";
            }
            return null;
        };

        String configText =
            "theme = Dracula\n" +
            "background = #000000\n" +
            "palette = 1=#ff0000\n";

        GhosttyConfig config = GhosttyConfig.parse(configText, provider, true);

        Assert.assertEquals(Integer.valueOf(0xFF000000), config.getBackground());
        Assert.assertEquals(Integer.valueOf(0xFFf8f8f2), config.getForeground());
        Assert.assertEquals(Integer.valueOf(0xFFff0000), config.getPaletteColor(1));
    }

    @Test
    public void testLoadFromFileAndBundledThemesDirectory() throws IOException {
        File userThemesDir = mTempFolder.newFolder("user_themes");
        File customTheme = new File(userThemesDir, "CustomTheme");
        try (FileOutputStream out = new FileOutputStream(customTheme)) {
            out.write("background = #101010\nforeground = #efefef\n".getBytes(StandardCharsets.UTF_8));
        }

        File configFile = mTempFolder.newFile("config");
        try (FileOutputStream out = new FileOutputStream(configFile)) {
            out.write("theme = CustomTheme\nfont-size = 16\n".getBytes(StandardCharsets.UTF_8));
        }

        GhosttyConfig.ThemeProvider provider = GhosttyConfig.createDefaultThemeProvider(null, userThemesDir);
        GhosttyConfig config = GhosttyConfig.load(configFile, provider, true);

        Assert.assertEquals(Integer.valueOf(0xFF101010), config.getBackground());
        Assert.assertEquals(Integer.valueOf(0xFFefefef), config.getForeground());
        Assert.assertEquals(16.0f, config.getFontSize(), 0.001f);

        GhosttyConfig missing = GhosttyConfig.load(new File(mTempFolder.getRoot(), "missing"), provider, true);
        Assert.assertEquals(GhosttyConfig.DEFAULT_FONT_SIZE, missing.getFontSize(), 0.001f);
        Assert.assertEquals(GhosttyConfig.DEFAULT_SCROLLBACK_LIMIT, missing.getScrollbackLimit());
    }

    @Test
    public void testBundledThemeAssetsParseCleanly() throws IOException {
        File assetsThemesDir = new File("src/main/assets/ghostty/themes");
        if (!assetsThemesDir.isDirectory()) {
            assetsThemesDir = new File("app/src/main/assets/ghostty/themes");
        }
        Assert.assertTrue("Bundled themes directory should exist", assetsThemesDir.isDirectory());

        String[] expectedThemes = {
            "Catppuccin Mocha", "Catppuccin Latte", "Dracula", "TokyoNight",
            "Gruvbox Dark", "Nord", "OneHalfDark", "Solarized Dark"
        };

        for (String themeName : expectedThemes) {
            File themeFile = new File(assetsThemesDir, themeName);
            Assert.assertTrue("Missing bundled theme: " + themeName, themeFile.isFile());
            String content = new String(Files.readAllBytes(themeFile.toPath()), StandardCharsets.UTF_8);
            GhosttyConfig themeConfig = GhosttyConfig.parse(content);
            Assert.assertNotNull("Theme missing background: " + themeName, themeConfig.getBackground());
            Assert.assertNotNull("Theme missing foreground: " + themeName, themeConfig.getForeground());
            Assert.assertEquals("Theme should define 16 ANSI colors: " + themeName, 16, themeConfig.getPalette().size());
        }
    }
}
