package com.termux.app.ghostty;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Unit tests for {@link GhosttyConfigWriter}.
 */
public class GhosttyConfigWriterTest {

    @Rule
    public TemporaryFolder mTempFolder = new TemporaryFolder();

    @Test
    public void applyUpdates_preservesCommentsAndUnknownKeys() {
        String input =
            "# My Ghostty config\n" +
            "\n" +
            "theme = Dracula\n" +
            "custom-user-key = keep-me\n" +
            "font-size = 12\n";

        Map<String, String> updates = new LinkedHashMap<>();
        updates.put("font-size", "16");

        String out = GhosttyConfigWriter.applyUpdates(input, updates);
        Assert.assertTrue(out.contains("# My Ghostty config\n"));
        Assert.assertTrue(out.contains("theme = Dracula\n"));
        Assert.assertTrue(out.contains("custom-user-key = keep-me\n"));
        Assert.assertTrue(out.contains("font-size = 16\n"));
        Assert.assertFalse(out.contains("font-size = 12"));
    }

    @Test
    public void applyUpdates_appendsMissingKeysAndQuotesSpaces() {
        Map<String, String> updates = new LinkedHashMap<>();
        updates.put("theme", "Catppuccin Mocha");
        updates.put("background-opacity", "0.85");

        String out = GhosttyConfigWriter.applyUpdates("# header\n", updates);
        Assert.assertEquals("# header\ntheme = \"Catppuccin Mocha\"\nbackground-opacity = 0.85\n", out);
    }

    @Test
    public void applyUpdates_removesKeyWhenValueIsNull() {
        String input = "theme = Nord\ncursor-style = bar\n";
        Map<String, String> updates = new LinkedHashMap<>();
        updates.put("theme", null);

        String out = GhosttyConfigWriter.applyUpdates(input, updates);
        Assert.assertEquals("cursor-style = bar\n", out);
    }

    @Test
    public void applyUpdates_emptyMapReturnsOriginal() {
        String input = "# untouched\nfont-size = 14\n";
        Assert.assertEquals(input, GhosttyConfigWriter.applyUpdates(input, new LinkedHashMap<>()));
    }

    @Test
    public void updateFile_createsMissingParentAndRoundTrips() throws IOException {
        File cfgFile = new File(mTempFolder.getRoot(), ".config/ghostty/config");
        GhosttyConfigWriter.setKey(cfgFile, "theme", "TokyoNight");
        GhosttyConfigWriter.setKey(cfgFile, "cursor-style", "bar");
        GhosttyConfigWriter.setKey(cfgFile, "theme", "Nord");

        String content = new String(Files.readAllBytes(cfgFile.toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(content.contains("theme = Nord\n"));
        Assert.assertTrue(content.contains("cursor-style = bar\n"));
        Assert.assertFalse(content.contains("TokyoNight"));

        GhosttyConfig parsed = GhosttyConfig.parse(content);
        Assert.assertEquals("Nord", parsed.getTheme());
        Assert.assertEquals(GhosttyConfig.CursorStyle.BAR, parsed.getCursorStyle());
    }
}
