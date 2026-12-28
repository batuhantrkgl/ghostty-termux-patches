package com.termux.app;

import com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment;

import org.junit.Test;

import java.util.HashMap;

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
    private static final String COMPAT_V1 = "/data/app/~~old==/com.batuhantrkgl.ghostty-1==/lib/arm64/libghostty-compat.so";
    private static final String COMPAT_V2 = "/data/app/~~new==/com.batuhantrkgl.ghostty-2==/lib/arm64/libghostty-compat.so";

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

    @Test
    public void applyCloneEnvironment_setsAllRuntimeOverrides() {
        HashMap<String, String> env = new HashMap<>();
        TermuxShellEnvironment.applyCloneEnvironment(env, PREFIX);
        assertEquals(PREFIX + "/lib", env.get("LD_LIBRARY_PATH"));
        assertEquals(PREFIX + "/bin/bash", env.get("SHELL"));
        assertEquals(PREFIX, env.get("TERMUX__PREFIX"));
        assertEquals(HOME, env.get("TERMUX__HOME"));
        assertEquals(null, env.get("LD_PRELOAD"));
        assertEquals(null, env.get("GHOSTTY_COMPAT_SO"));
        assertEquals(PREFIX + "/etc/apt/apt.conf", env.get("APT_CONFIG"));
        assertEquals(PREFIX + "/etc/tls/cert.pem", env.get("SSL_CERT_FILE"));
        assertEquals(PREFIX + "/etc/tls/cert.pem", env.get("CURL_CA_BUNDLE"));
        assertEquals(PREFIX + "/etc/tls/openssl.cnf", env.get("OPENSSL_CONF"));
        assertEquals(PREFIX + "/share/terminfo", env.get("TERMINFO"));
        assertEquals(PREFIX + "/share/terminfo", env.get("TERMINFO_DIRS"));
        assertEquals(PREFIX + "/share/nvim/runtime", env.get("VIMRUNTIME"));
        assertEquals(PREFIX + "/share/vim", env.get("VIM"));
        assertEquals(PREFIX + "/var/run", env.get("TMUX_TMPDIR"));
        assertEquals(PREFIX + "/var/run", env.get("XDG_RUNTIME_DIR"));
        assertEquals(PREFIX + "/share", env.get("XDG_DATA_DIRS"));
        assertEquals(PREFIX + "/share/man", env.get("MANPATH"));
        assertEquals(PREFIX + "/libexec/git-core", env.get("GIT_EXEC_PATH"));
        assertEquals(PREFIX + "/share/git-core/templates", env.get("GIT_TEMPLATE_DIR"));
        assertEquals(PREFIX + "/lib/pkgconfig:" + PREFIX + "/share/pkgconfig", env.get("PKG_CONFIG_PATH"));
    }

    @Test
    public void applyCloneEnvironment_withCompatSoSetsPreloadAndShell() {
        HashMap<String, String> env = new HashMap<>();
        TermuxShellEnvironment.applyCloneEnvironment(env, PREFIX, COMPAT_V1);
        assertEquals(PREFIX + "/bin/bash", env.get("SHELL"));
        assertEquals(COMPAT_V1, env.get("LD_PRELOAD"));
        assertEquals(COMPAT_V1, env.get("GHOSTTY_COMPAT_SO"));
    }

    @Test
    public void applyCloneEnvironment_omitsLdLibraryPathWhenRunpathMarkerPresent() throws Exception {
        java.io.File tmpPrefix = java.nio.file.Files.createTempDirectory("ghostty-rp-env-").toFile();
        java.io.File etcDir = new java.io.File(tmpPrefix, "etc");
        java.io.File marker = new java.io.File(etcDir, ".ghostty-runpath-v1");
        try {
            HashMap<String, String> before = new HashMap<>();
            before.put("LD_LIBRARY_PATH", "/stale");
            TermuxShellEnvironment.applyCloneEnvironment(before, tmpPrefix.getAbsolutePath());
            assertEquals(tmpPrefix.getAbsolutePath() + "/lib", before.get("LD_LIBRARY_PATH"));

            assertTrue(etcDir.mkdirs());
            java.nio.file.Files.write(marker.toPath(), "1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            HashMap<String, String> after = new HashMap<>();
            after.put("LD_LIBRARY_PATH", "/stale");
            TermuxShellEnvironment.applyCloneEnvironment(after, tmpPrefix.getAbsolutePath());
            assertFalse(after.containsKey("LD_LIBRARY_PATH"));
        } finally {
            marker.delete();
            etcDir.delete();
            tmpPrefix.delete();
        }
    }

    @Test
    public void buildAmShimScript_routesThroughTermuxAmSocketAndRewritesMainAppTargets() throws Exception {
        String script = TermuxInstaller.buildAmShimScript(PKG, PREFIX);
        assertTrue(script.contains(TermuxInstaller.GHOSTTY_AM_SHIM_MARKER));
        assertTrue(script.contains("PKG='" + PKG + "'"));
        assertTrue(script.contains("exec \"$AM_SOCKET_BIN\" \"$CMD\""));
        assertFalse(script.contains("AM_APK_PATH"));
        assertFalse(script.contains("app_process"));
        assertFalse(script.contains("unset LD_LIBRARY_PATH LD_PRELOAD"));
        assertFalse(script.contains("com.termux.api"));

        // Execute the generated POSIX shell script with a stub termux-am-socket binary
        java.io.File tmpDir = java.nio.file.Files.createTempDirectory("ghostty-am-test-").toFile();
        java.io.File binDir = new java.io.File(tmpDir, "bin");
        assertTrue(binDir.mkdirs());
        java.io.File stubSock = new java.io.File(binDir, "termux-am-socket");
        java.nio.file.Files.write(stubSock.toPath(),
            "#!/bin/sh\nprintf '%s' \"$1\"\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(stubSock.setExecutable(true));
        java.io.File shimFile = new java.io.File(binDir, "am");
        String runnableScript = TermuxInstaller.buildAmShimScript(PKG, tmpDir.getAbsolutePath())
            .replace("#!" + tmpDir.getAbsolutePath() + "/bin/sh", "#!/bin/sh");
        java.nio.file.Files.write(shimFile.toPath(), runnableScript.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(shimFile.setExecutable(true));

        String storageOut = runCommand(tmpDir.getAbsolutePath(), shimFile.getAbsolutePath(),
            "broadcast", "--user", "0", "-a", "com.termux.app.reload_style",
            "--es", "com.termux.app.reload_style", "storage", "com.termux");
        assertEquals(
            "'broadcast' '--user' '0' '-a' '" + PKG + ".app.reload_style' '--es' '" + PKG + ".app.reload_style' 'storage' '" + PKG + "'",
            storageOut);

        String wakeOut = runCommand(tmpDir.getAbsolutePath(), shimFile.getAbsolutePath(),
            "startservice", "--user", "0", "-a", "com.termux.service_wake_lock",
            "com.termux/com.termux.app.TermuxService");
        assertEquals(
            "'startservice' '--user' '0' '-a' '" + PKG + ".service_wake_lock' '" + PKG + "/com.termux.app.TermuxService'",
            wakeOut);

        String pluginOut = runCommand(tmpDir.getAbsolutePath(), shimFile.getAbsolutePath(),
            "broadcast", "-a", "com.termux.api.API_ACTION", "com.termux.api", "-d", "/tmp/it's a file.pdf");
        assertEquals(
            "'broadcast' '-a' 'com.termux.api.API_ACTION' 'com.termux.api' '-d' '/tmp/it'\\''s a file.pdf'",
            pluginOut);

        stubSock.delete();
        shimFile.delete();
        binDir.delete();
        tmpDir.delete();
    }

    private static String runCommand(String prefix, String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("PREFIX", prefix);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = p.getInputStream().read(buf)) != -1) out.write(buf, 0, n);
        assertEquals(0, p.waitFor());
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    public void needsTermuxEnvRefresh_detectsMissingShellAndNativeDirRotation() {
        assertTrue(TermuxInstaller.needsTermuxEnvRefresh(null, COMPAT_V1));
        assertTrue(TermuxInstaller.needsTermuxEnvRefresh("", COMPAT_V1));
        assertTrue(TermuxInstaller.needsTermuxEnvRefresh(
            "LD_PRELOAD=" + COMPAT_V1 + "\nGHOSTTY_COMPAT_SO=" + COMPAT_V1 + "\n", COMPAT_V1));
        String v1Env = "SHELL=" + PREFIX + "/bin/bash\nTERMUX__PREFIX=" + PREFIX + "\nLD_PRELOAD=\"" + COMPAT_V1 + "\"\nGHOSTTY_COMPAT_SO=\"" + COMPAT_V1 + "\"\n";
        assertFalse(TermuxInstaller.needsTermuxEnvRefresh(v1Env, COMPAT_V1));
        assertTrue(TermuxInstaller.needsTermuxEnvRefresh(v1Env, COMPAT_V2));
        assertTrue(TermuxInstaller.needsTermuxEnvRefresh(
            "SHELL=" + PREFIX + "/bin/bash\nLD_PRELOAD=\"" + COMPAT_V1 + "\"\nGHOSTTY_COMPAT_SO=\"" + COMPAT_V1 + "\"\n", COMPAT_V1));
        String singleQuoted = "SHELL='" + PREFIX + "/bin/bash'\nTERMUX__PREFIX='" + PREFIX + "'\nLD_PRELOAD='" + COMPAT_V2 + "'\nGHOSTTY_COMPAT_SO='" + COMPAT_V2 + "'\n";
        assertFalse(TermuxInstaller.needsTermuxEnvRefresh(singleQuoted, COMPAT_V2));
        assertFalse(TermuxInstaller.needsTermuxEnvRefresh("SHELL=" + PREFIX + "/bin/bash\nTERMUX__PREFIX=" + PREFIX + "\n", null));
    }

    @Test
    public void setupShellCommandArguments_rewritesComTermuxShebang() throws Exception {
        java.io.File tmp = java.io.File.createTempFile("ghostty-shebang-", ".sh");
        tmp.deleteOnExit();
        java.nio.file.Files.write(tmp.toPath(),
            "#!/data/data/com.termux/files/usr/bin/sh\necho hi\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String[] args = com.termux.shared.termux.shell.TermuxShellUtils.setupShellCommandArguments(
            tmp.getAbsolutePath(), new String[]{"--flag"});
        assertEquals(com.termux.shared.termux.TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/sh", args[0]);
        assertEquals(tmp.getAbsolutePath(), args[1]);
        assertEquals("--flag", args[2]);
    }

    @Test
    public void patchLoginScriptContent_preservesGhosttyCompatSoIdempotently() {
        String orig = "export LD_PRELOAD=\"/data/data/com.termux/files/usr/lib/libtermux-exec-ld-preload.so\"\n";
        String once = TermuxInstaller.patchLoginScriptContent(orig);
        assertTrue(once.contains("export LD_PRELOAD=\"${GHOSTTY_COMPAT_SO:+$GHOSTTY_COMPAT_SO:}/data/data/com.termux/files/usr/lib/libtermux-exec-ld-preload.so\""));
        assertEquals(once, TermuxInstaller.patchLoginScriptContent(once));
    }

    @Test
    public void needsCloneDefaultMirror_trueOnlyWhenDefaultExistsAndChosenAbsent() throws Exception {
        java.io.File tmpPrefix = java.nio.file.Files.createTempDirectory("ghostty-mirror-test-").toFile();
        java.io.File mirrorsDir = new java.io.File(tmpPrefix, "etc/termux/mirrors");
        java.io.File defaultMirror = new java.io.File(mirrorsDir, "default");
        java.io.File chosen = new java.io.File(tmpPrefix, "etc/termux/chosen_mirrors");
        try {
            assertFalse(TermuxInstaller.needsCloneDefaultMirror(tmpPrefix));
            assertTrue(mirrorsDir.mkdirs());
            java.nio.file.Files.write(defaultMirror.toPath(), "MAIN=\"https://packages-cf.termux.dev/apt/termux-main\"\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertTrue(TermuxInstaller.needsCloneDefaultMirror(tmpPrefix));
            java.nio.file.Files.createSymbolicLink(chosen.toPath(), java.nio.file.Paths.get("mirrors/default"));
            assertFalse(TermuxInstaller.needsCloneDefaultMirror(tmpPrefix));
        } finally {
            chosen.delete();
            defaultMirror.delete();
            mirrorsDir.delete();
            new java.io.File(tmpPrefix, "etc/termux").delete();
            new java.io.File(tmpPrefix, "etc").delete();
            tmpPrefix.delete();
        }
    }
}
