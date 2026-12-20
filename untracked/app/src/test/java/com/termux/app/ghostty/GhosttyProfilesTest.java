package com.termux.app.ghostty;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

public class GhosttyProfilesTest {

    @Rule
    public TemporaryFolder mTempFolder = new TemporaryFolder();

    @Test public void parse_ignoresCommentsAndMalformedLines() {
        String raw =
            "# comment\n" +
            "\n" +
            "no-tab-here\n" +
            "Server\tssh user@example.com\n" +
            "Tmux\ttmux new -A -s main\n";
        List<GhosttyProfiles.Profile> list = GhosttyProfiles.parse(raw);
        Assert.assertEquals(2, list.size());
        Assert.assertEquals("Server", list.get(0).name);
        Assert.assertEquals("ssh user@example.com", list.get(0).command);
        Assert.assertEquals("Tmux", list.get(1).name);
    }

    @Test public void saveAndLoad_roundTrip() throws IOException {
        File file = new File(mTempFolder.getRoot(), ".config/ghostty/profiles.conf");
        List<GhosttyProfiles.Profile> src = Arrays.asList(
            new GhosttyProfiles.Profile("Prod SSH", "ssh root@10.0.0.1"),
            new GhosttyProfiles.Profile("Logs", "journalctl -f")
        );
        GhosttyProfiles.save(file, src);
        List<GhosttyProfiles.Profile> loaded = GhosttyProfiles.load(file);
        Assert.assertEquals(2, loaded.size());
        Assert.assertEquals("Prod SSH", loaded.get(0).name);
        Assert.assertEquals("journalctl -f", loaded.get(1).command);
    }

    @Test public void load_missingFileReturnsEmptyList() throws IOException {
        Assert.assertTrue(GhosttyProfiles.load(new File(mTempFolder.getRoot(), "nope.conf")).isEmpty());
    }
}
