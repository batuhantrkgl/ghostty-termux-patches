package com.termux.app.ghostty;

import com.termux.app.ghostty.GhosttyApiProtocol.NotificationOptions;
import com.termux.app.ghostty.GhosttyApiProtocol.Request;
import com.termux.app.ghostty.GhosttyApiProtocol.Response;
import com.termux.app.ghostty.GhosttyApiProtocol.ShareOptions;
import com.termux.app.ghostty.GhosttyApiProtocol.ToastOptions;
import com.termux.app.ghostty.GhosttyApiProtocol.VibrateOptions;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GhosttyApiProtocolTest {

    @Test
    public void requestRoundTrip_preservesUtf8AndBinaryStdin() throws Exception {
        byte[] stdin = "line1\nmerhaba 🌍\n".getBytes(StandardCharsets.UTF_8);
        Request orig = new Request(Arrays.asList("clipboard-set", "--flag"), stdin);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GhosttyApiProtocol.writeRequest(out, orig);

        Request parsed = GhosttyApiProtocol.readRequest(new ByteArrayInputStream(out.toByteArray()));
        assertEquals("clipboard-set", parsed.command());
        assertEquals(orig.args, parsed.args);
        assertArrayEquals(stdin, parsed.stdin);
    }

    @Test
    public void responseRoundTrip_preservesExitCodeStdoutAndStderr() throws Exception {
        Response orig = new Response(
            42,
            "ok\n".getBytes(StandardCharsets.UTF_8),
            "warn\n".getBytes(StandardCharsets.UTF_8));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GhosttyApiProtocol.writeResponse(out, orig);

        Response parsed = GhosttyApiProtocol.readResponse(new ByteArrayInputStream(out.toByteArray()));
        assertEquals(42, parsed.exitCode);
        assertEquals("ok\n", new String(parsed.stdout, StandardCharsets.UTF_8));
        assertEquals("warn\n", new String(parsed.stderr, StandardCharsets.UTF_8));
    }

    @Test
    public void parseToast_handlesFlagsPositionalAndStdin() {
        ToastOptions o1 = GhosttyApiProtocol.parseToast(Arrays.asList("toast", "-s", "-g", "top", "hello", "world"), "");
        assertTrue(o1.shortDuration);
        assertEquals("top", o1.gravity);
        assertEquals("hello world", o1.text);

        ToastOptions o2 = GhosttyApiProtocol.parseToast(Collections.singletonList("toast"), "from stdin\n");
        assertFalse(o2.shortDuration);
        assertEquals("bottom", o2.gravity);
        assertEquals("from stdin", o2.text);
    }

    @Test
    public void parseVibrate_validatesDurationAndForce() {
        VibrateOptions v1 = GhosttyApiProtocol.parseVibrate(Arrays.asList("vibrate", "-d", "250", "-f"));
        assertEquals(250L, v1.durationMs);
        assertTrue(v1.force);

        VibrateOptions v2 = GhosttyApiProtocol.parseVibrate(Arrays.asList("vibrate", "-d", "999999"));
        assertEquals(1000L, v2.durationMs);
        assertFalse(v2.force);
    }

    @Test
    public void parseNotification_readsFlagsAndStdinFallback() {
        NotificationOptions n1 = GhosttyApiProtocol.parseNotification(
            Arrays.asList("notification", "-t", "Build", "--id", "b1", "--priority", "high", "--ongoing"),
            "Passed!\n");
        assertEquals("Build", n1.title);
        assertEquals("Passed!", n1.content);
        assertEquals("b1", n1.id);
        assertEquals("high", n1.priority);
        assertTrue(n1.ongoing);

        NotificationOptions n2 = GhosttyApiProtocol.parseNotification(
            Arrays.asList("notification", "-c", "Explicit"),
            "Ignored\n");
        assertEquals("Explicit", n2.content);
    }

    @Test
    public void parseShare_handlesFileAndText() {
        ShareOptions s1 = GhosttyApiProtocol.parseShare(
            Arrays.asList("share", "-a", "view", "-c", "application/pdf", "-t", "Doc", "/tmp/a.pdf"),
            "");
        assertEquals("view", s1.action);
        assertEquals("application/pdf", s1.contentType);
        assertEquals("Doc", s1.title);
        assertEquals("/tmp/a.pdf", s1.filePath);
        assertEquals("", s1.text);

        ShareOptions s2 = GhosttyApiProtocol.parseShare(
            Arrays.asList("share", "-t", "Note"),
            "hello share");
        assertNull(s2.filePath);
        assertEquals("hello share", s2.text);
    }

    @Test
    public void jsonEscape_andShimScript() {
        assertEquals("a\\\"b\\\\c\\n\\t", GhosttyApiProtocol.jsonEscape("a\"b\\c\n\t"));
        String shim = GhosttyApiProtocol.buildShimScript("com.batuhantrkgl.ghostty", "/lib/libghostty-api.so", "clipboard-get");
        assertTrue(shim.contains("# ghostty-api-shim-v1"));
        assertTrue(shim.contains("GHOSTTY_API_SOCK=\"com.batuhantrkgl.ghostty.api\""));
        assertTrue(shim.contains("\"/lib/libghostty-api.so\" clipboard-get \"$@\""));
    }
}
