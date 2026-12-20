package com.termux.app.ghostty;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GhosttyUpdateCheckerTest {

    @Test
    public void parseSemver_handlesValidTags() {
        assertArrayEquals(new int[]{0, 3, 2}, GhosttyUpdateChecker.parseSemver("v0.3.2"));
        assertArrayEquals(new int[]{1, 2, 0}, GhosttyUpdateChecker.parseSemver("1.2"));
        assertArrayEquals(new int[]{2, 10, 4}, GhosttyUpdateChecker.parseSemver("V2.10.4-rc1+build9"));
    }

    @Test
    public void parseSemver_rejectsInvalidTags() {
        assertNull(GhosttyUpdateChecker.parseSemver(null));
        assertNull(GhosttyUpdateChecker.parseSemver(""));
        assertNull(GhosttyUpdateChecker.parseSemver("nightly"));
        assertNull(GhosttyUpdateChecker.parseSemver("v1.2.x"));
        assertNull(GhosttyUpdateChecker.parseSemver("v1"));
    }

    @Test
    public void isNewerVersion_comparesNumericSegments() {
        assertTrue(GhosttyUpdateChecker.isNewerVersion("v0.3.2", "v0.3.3"));
        assertTrue(GhosttyUpdateChecker.isNewerVersion("v0.3.2", "v0.3.10"));
        assertTrue(GhosttyUpdateChecker.isNewerVersion("v0.9.9", "v1.0.0"));
        assertTrue(GhosttyUpdateChecker.isNewerVersion("", "v0.3.3"));
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v0.3.3", "v0.3.3"));
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v0.3.10", "v0.3.2"));
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v0.3.3", "invalid"));
    }
}
