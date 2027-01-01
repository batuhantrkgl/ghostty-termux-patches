package com.termux.app.ghostty;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.StringReader;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GhosttyCompanionFeaturesTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void listRunnableScripts_filtersAndSortsExecutables() throws Exception {
        File dir = tmp.newFolder("boot");
        File s2 = new File(dir, "02-sync.sh");
        File s1 = new File(dir, "01-sshd.sh");
        File nonExec = new File(dir, "03-readme.txt");
        File hidden = new File(dir, ".hidden.sh");
        File subDir = new File(dir, "subdir");

        assertTrue(s2.createNewFile() && s2.setExecutable(true));
        assertTrue(s1.createNewFile() && s1.setExecutable(true));
        assertTrue(nonExec.createNewFile() && nonExec.setExecutable(false));
        assertTrue(hidden.createNewFile() && hidden.setExecutable(true));
        assertTrue(subDir.mkdir());

        List<File> runnable = GhosttyBootRunner.listRunnableScripts(dir);
        assertEquals(2, runnable.size());
        assertEquals("01-sshd.sh", runnable.get(0).getName());
        assertEquals("02-sync.sh", runnable.get(1).getName());
    }

    @Test
    public void listShortcuts_ordersForegroundBeforeTasksAndRespectsLimit() throws Exception {
        File home = tmp.newFolder("home");
        File shortcuts = new File(home, ".shortcuts");
        File tasks = new File(shortcuts, "tasks");
        assertTrue(tasks.mkdirs());

        File fg1 = new File(shortcuts, "a-ssh.sh");
        File fg2 = new File(shortcuts, "b-top.sh");
        File bg1 = new File(tasks, "01-backup.sh");
        assertTrue(fg1.createNewFile() && fg1.setExecutable(true));
        assertTrue(fg2.createNewFile() && fg2.setExecutable(true));
        assertTrue(bg1.createNewFile() && bg1.setExecutable(true));

        List<GhosttyShortcutWidgetProvider.ShortcutEntry> all = GhosttyShortcutWidgetProvider.listShortcuts(home, 5);
        assertEquals(3, all.size());
        assertEquals("a-ssh.sh", all.get(0).file.getName());
        assertFalse(all.get(0).background);
        assertEquals("b-top.sh", all.get(1).file.getName());
        assertFalse(all.get(1).background);
        assertEquals("01-backup.sh", all.get(2).file.getName());
        assertTrue(all.get(2).background);

        List<GhosttyShortcutWidgetProvider.ShortcutEntry> capped = GhosttyShortcutWidgetProvider.listShortcuts(home, 2);
        assertEquals(2, capped.size());
    }

    @Test
    public void parseTermuxColorsProperties_parsesCoreAndPaletteColors() throws Exception {
        String props = ""
            + "# Termux:Styling scheme\n"
            + "background=#1a1b26\n"
            + "foreground: #c0caf5\n"
            + "cursor=#7aa2f7\n"
            + "color0=#15161e\n"
            + "color15=#c0caf5\n"
            + "invalid=notacolor\n";

        GhosttyConfig cfg = GhosttyConfig.parseTermuxColorsProperties(new StringReader(props));
        assertEquals(Integer.valueOf(0xFF1A1B26), cfg.getBackground());
        assertEquals(Integer.valueOf(0xFFC0CAF5), cfg.getForeground());
        assertEquals(Integer.valueOf(0xFF7AA2F7), cfg.getCursorColor());
        assertEquals(Integer.valueOf(0xFF15161E), cfg.getPalette().get(0));
        assertEquals(Integer.valueOf(0xFFC0CAF5), cfg.getPalette().get(15));
    }
}
