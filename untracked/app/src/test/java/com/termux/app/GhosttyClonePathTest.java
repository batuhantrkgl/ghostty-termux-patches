package com.termux.app;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GhosttyClonePathTest {

    private static final String PKG = "com.batuhantrkgl.ghostty";
    private static final String PREFIX = "/data/data/" + PKG + "/files/usr";
    private static final String HOME = "/data/data/" + PKG + "/files/home";
    private static final String CACHE = "/data/data/" + PKG + "/cache";
    private static final String DPKG_V1 = "/data/app/~~old==/com.batuhantrkgl.ghostty-1==/lib/arm64/libdpkg-ghostty.so";
    private static final String DPKG_V2 = "/data/app/~~new==/com.batuhantrkgl.ghostty-2==/lib/arm64/libdpkg-ghostty.so";

    @Test
    public void rewriteCloneTargetPath_rewritesUsrHomeAndCache() {
        assertEquals(PREFIX + "/share/termux-keyring/grimler.gpg",
            TermuxInstaller.rewriteCloneTargetPath(
                "/data/data/com.termux/files/usr/share/termux-keyring/grimler.gpg", PKG, PREFIX, HOME, CACHE));
        assertEquals(HOME + "/.bashrc",
            TermuxInstaller.rewriteCloneTargetPath(
                "/data/data/com.termux/files/home/.bashrc", PKG, PREFIX, HOME, CACHE));
        assertEquals(CACHE + "/apt/archives",
            TermuxInstaller.rewriteCloneTargetPath(
                "/data/data/com.termux/cache/apt/archives", PKG, PREFIX, HOME, CACHE));
    }

    @Test
    public void rewriteCloneTargetPath_leavesStockTermuxAndRelativePathsAlone() {
        assertEquals("/data/data/com.termux/files/usr/bin/sh",
            TermuxInstaller.rewriteCloneTargetPath(
                "/data/data/com.termux/files/usr/bin/sh", "com.termux",
                "/data/data/com.termux/files/usr", "/data/data/com.termux/files/home",
                "/data/data/com.termux/cache"));
        assertEquals("../lib/libfoo.so",
            TermuxInstaller.rewriteCloneTargetPath("../lib/libfoo.so", PKG, PREFIX, HOME, CACHE));
        assertEquals("/system/bin/sh",
            TermuxInstaller.rewriteCloneTargetPath("/system/bin/sh", PKG, PREFIX, HOME, CACHE));
    }

    @Test
    public void buildCloneAptConfig_containsAllRequiredDirectives() {
        String conf = TermuxInstaller.buildCloneAptConfig(PREFIX, DPKG_V1);
        assertTrue(conf.contains("Dir \"" + PREFIX + "\";"));
        assertTrue(conf.contains("Dir::Cache \"" + PREFIX + "/var/cache/apt\";"));
        assertTrue(conf.contains("Dir::Bin::dpkg \"" + DPKG_V1 + "\";"));
        assertTrue(conf.contains("Dir::Bin::apt-key \"" + PREFIX + "/bin/apt-key\";"));
        assertTrue(conf.contains("Dir::Bin::xz \"" + PREFIX + "/bin/xz\";"));
        assertTrue(conf.contains("Dir::Bin::zstd \"" + PREFIX + "/bin/zstd\";"));
        assertTrue(conf.contains("Acquire::https::CaInfo \"" + PREFIX + "/etc/tls/cert.pem\";"));
    }

    @Test
    public void needsCloneAptRepair_returnsTrueWhenMissingOrNull() {
        assertTrue(TermuxInstaller.needsCloneAptRepair(null, DPKG_V1, DPKG_V1));
        assertTrue(TermuxInstaller.needsCloneAptRepair("", DPKG_V1, DPKG_V1));
    }

    @Test
    public void needsCloneAptRepair_returnsTrueWhenAptKeyOrCaInfoMissing() {
        String withoutAptKey = "Acquire::https::CaInfo \"x\";\nDir::Bin::dpkg \"" + DPKG_V1 + "\";\n";
        assertTrue(TermuxInstaller.needsCloneAptRepair(withoutAptKey, DPKG_V1, DPKG_V1));

        String withoutCa = "Dir::Bin::apt-key \"x\";\nDir::Bin::dpkg \"" + DPKG_V1 + "\";\n";
        assertTrue(TermuxInstaller.needsCloneAptRepair(withoutCa, DPKG_V1, DPKG_V1));
    }

    @Test
    public void needsCloneAptRepair_detectsNativeLibraryDirRotationAfterAppUpdate() {
        String oldConf = TermuxInstaller.buildCloneAptConfig(PREFIX, DPKG_V1);
        // Same path everywhere -> no repair needed
        assertFalse(TermuxInstaller.needsCloneAptRepair(oldConf, DPKG_V1, DPKG_V1));
        // App updated -> Android randomized nativeLibraryDir from DPKG_V1 to DPKG_V2
        assertTrue(TermuxInstaller.needsCloneAptRepair(oldConf, DPKG_V2, DPKG_V1));
        assertTrue(TermuxInstaller.needsCloneAptRepair(oldConf, DPKG_V2, DPKG_V2));
        // apt.conf updated, bin/dpkg symlink still stale
        String newConf = TermuxInstaller.buildCloneAptConfig(PREFIX, DPKG_V2);
        assertTrue(TermuxInstaller.needsCloneAptRepair(newConf, DPKG_V2, DPKG_V1));
        assertTrue(TermuxInstaller.needsCloneAptRepair(newConf, DPKG_V2, null));
        // Both updated -> clean
        assertFalse(TermuxInstaller.needsCloneAptRepair(newConf, DPKG_V2, DPKG_V2));
    }

    @Test
    public void needsCloneAptRepair_ignoresDpkgCheckWhenExpectedDpkgNull() {
        String conf = TermuxInstaller.buildCloneAptConfig(PREFIX, PREFIX + "/bin/dpkg");
        assertFalse(TermuxInstaller.needsCloneAptRepair(conf, null, null));
    }

    @Test
    public void rewriteCloneTargetPath_isIdempotent() {
        String once = TermuxInstaller.rewriteCloneTargetPath(
            "/data/data/com.termux/files/usr/bin/zipinfo", PKG, PREFIX, HOME, CACHE);
        String twice = TermuxInstaller.rewriteCloneTargetPath(once, PKG, PREFIX, HOME, CACHE);
        assertEquals(once, twice);
    }
}
