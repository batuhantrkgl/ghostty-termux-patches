package com.termux.app.ghostty;

import org.json.JSONException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class GhosttyUpdateCheckerTest {

    private static final String SAMPLE_RELEASE_JSON = "{"
        + "\"tag_name\": \"v0.5.0\","
        + "\"html_url\": \"https://github.com/batuhantrkgl/ghostty-termux-patches/releases/tag/v0.5.0\","
        + "\"body\": \"Fix update checker and add tests\","
        + "\"assets\": ["
        + "  {\"name\": \"SHA256SUMS.txt\", \"browser_download_url\": \"https://example.com/SHA256SUMS.txt\"},"
        + "  {\"name\": \"termux-app_apt-android-7-release_arm64-v8a.apk\", \"browser_download_url\": \"https://example.com/arm64.apk\"},"
        + "  {\"name\": \"termux-app_apt-android-7-release_x86_64.apk\", \"browser_download_url\": \"https://example.com/x86_64.apk\"}"
        + "]"
        + "}";

    private static final class MockResponse {
        final int code;
        final String body;
        MockResponse(int code, String body) { this.code = code; this.body = body; }
    }

    private ServerSocket serverSocket;
    private Thread serverThread;
    private volatile boolean running;
    private final Map<String, MockResponse> routes = new ConcurrentHashMap<>();
    private String baseUrl;

    @Before
    public void setUp() throws Exception {
        serverSocket = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort();
        running = true;
        serverThread = new Thread(() -> {
            while (running) {
                try (Socket s = serverSocket.accept()) {
                    BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                    String reqLine = r.readLine();
                    if (reqLine == null) continue;
                    String[] parts = reqLine.split(" ");
                    String path = parts.length >= 2 ? parts[1] : "/";
                    MockResponse resp = routes.getOrDefault(path, new MockResponse(404, "not found"));
                    byte[] payload = resp.body.getBytes(StandardCharsets.UTF_8);
                    String statusText = resp.code == 200 ? "OK" : (resp.code == 403 ? "Forbidden" : "Error");
                    String headers = "HTTP/1.1 " + resp.code + " " + statusText + "\r\n"
                        + "Content-Type: application/json\r\n"
                        + "Content-Length: " + payload.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                    OutputStream out = s.getOutputStream();
                    out.write(headers.getBytes(StandardCharsets.UTF_8));
                    out.write(payload);
                    out.flush();
                } catch (Exception ignored) {
                    if (!running) break;
                }
            }
        }, "MockHttpTest");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    @After
    public void tearDown() throws Exception {
        stopServer();
    }

    private void stopServer() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Exception ignored) {}
        }
    }

    private void respond(String path, int code, String body) {
        routes.put(path, new MockResponse(code, body));
    }

    // --- parseSemver ---

    @Test
    public void parseSemver_valid3Part() {
        assertArrayEquals(new int[]{0, 4, 2}, GhosttyUpdateChecker.parseSemver("v0.4.2"));
    }

    @Test
    public void parseSemver_valid2Part() {
        assertArrayEquals(new int[]{1, 2, 0}, GhosttyUpdateChecker.parseSemver("1.2"));
    }

    @Test
    public void parseSemver_handlesUppercaseVAndPrereleaseAndMetadata() {
        assertArrayEquals(new int[]{2, 10, 4}, GhosttyUpdateChecker.parseSemver("  V2.10.4-rc1+build9  "));
    }

    @Test
    public void parseSemver_rejectsNullEmptyAndGarbage() {
        assertNull(GhosttyUpdateChecker.parseSemver(null));
        assertNull(GhosttyUpdateChecker.parseSemver(""));
        assertNull(GhosttyUpdateChecker.parseSemver("   "));
        assertNull(GhosttyUpdateChecker.parseSemver("nightly"));
        assertNull(GhosttyUpdateChecker.parseSemver("v1.2.x"));
        assertNull(GhosttyUpdateChecker.parseSemver("v1"));
        assertNull(GhosttyUpdateChecker.parseSemver("v1..2"));
        assertNull(GhosttyUpdateChecker.parseSemver("v1.-2.3"));
        assertNull(GhosttyUpdateChecker.parseSemver("v1.2.3.4"));
    }

    // --- isNewerVersion ---

    @Test
    public void isNewerVersion_patchBump() {
        assertTrue(GhosttyUpdateChecker.isNewerVersion("v0.4.1", "v0.4.2"));
    }

    @Test
    public void isNewerVersion_multiDigitPatchBump() {
        assertTrue(GhosttyUpdateChecker.isNewerVersion("v0.4.2", "v0.4.10"));
    }

    @Test
    public void isNewerVersion_majorBump() {
        assertTrue(GhosttyUpdateChecker.isNewerVersion("v0.99.99", "v1.0.0"));
    }

    @Test
    public void isNewerVersion_emptyCurrentAcceptsValidLatest() {
        assertTrue(GhosttyUpdateChecker.isNewerVersion("", "v0.4.2"));
    }

    @Test
    public void isNewerVersion_sameVersionReturnsFalse() {
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v0.4.2", "v0.4.2"));
        assertFalse(GhosttyUpdateChecker.isNewerVersion("0.4.2", "v0.4.2"));
    }

    @Test
    public void isNewerVersion_olderVersionReturnsFalse() {
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v0.4.10", "v0.4.2"));
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v1.0.0", "v0.9.9"));
    }

    @Test
    public void isNewerVersion_invalidLatestReturnsFalse() {
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v0.4.2", "nightly"));
        assertFalse(GhosttyUpdateChecker.isNewerVersion("v0.4.2", null));
    }

    // --- shouldAutoCheck ---

    @Test
    public void shouldAutoCheck_skipsWhenCurrentTagEmpty() {
        assertFalse(GhosttyUpdateChecker.shouldAutoCheck("", 0L, 1_000_000L, 1000L));
        assertFalse(GhosttyUpdateChecker.shouldAutoCheck(null, 0L, 1_000_000L, 1000L));
    }

    @Test
    public void shouldAutoCheck_runsWhenNeverCheckedBefore() {
        assertTrue(GhosttyUpdateChecker.shouldAutoCheck("v0.4.2", 0L, 1_000_000L, GhosttyUpdateChecker.CHECK_INTERVAL_MS));
    }

    @Test
    public void shouldAutoCheck_respectsInterval() {
        long t = 1_700_000_000_000L;
        long interval = GhosttyUpdateChecker.CHECK_INTERVAL_MS;
        assertFalse(GhosttyUpdateChecker.shouldAutoCheck("v0.4.2", t, t + interval - 1, interval));
        assertTrue(GhosttyUpdateChecker.shouldAutoCheck("v0.4.2", t, t + interval, interval));
    }

    @Test
    public void shouldAutoCheck_handlesBackwardsClockSafely() {
        assertTrue(GhosttyUpdateChecker.shouldAutoCheck("v0.4.2", 2_000_000L, 1_000_000L, 500_000L));
    }

    // --- shouldShowUpdate ---

    @Test
    public void shouldShowUpdate_respectsSkippedTagForAutoButNotManual() {
        assertFalse(GhosttyUpdateChecker.shouldShowUpdate("v0.4.2", "v0.5.0", "v0.5.0", false));
        assertFalse(GhosttyUpdateChecker.shouldShowUpdate("v0.4.2", "v0.5.0", "V0.5.0", false));
        assertTrue(GhosttyUpdateChecker.shouldShowUpdate("v0.4.2", "v0.5.0", "v0.5.0", true));
        assertTrue(GhosttyUpdateChecker.shouldShowUpdate("v0.4.2", "v0.5.1", "v0.5.0", false));
    }

    @Test
    public void shouldShowUpdate_neverShowsWhenNotNewer() {
        assertFalse(GhosttyUpdateChecker.shouldShowUpdate("v0.5.0", "v0.5.0", "", true));
        assertFalse(GhosttyUpdateChecker.shouldShowUpdate("v0.6.0", "v0.5.0", "", true));
    }

    // --- parseReleaseJson ---

    @Test
    public void parseReleaseJson_parsesFieldsAndAssets() throws Exception {
        GhosttyUpdateChecker.ReleaseInfo info = GhosttyUpdateChecker.parseReleaseJson(SAMPLE_RELEASE_JSON);
        assertEquals("v0.5.0", info.tagName);
        assertEquals("https://github.com/batuhantrkgl/ghostty-termux-patches/releases/tag/v0.5.0", info.htmlUrl);
        assertEquals("Fix update checker and add tests", info.body);
        assertEquals(3, info.assets.size());
        assertEquals("https://example.com/arm64.apk", info.assets.get(1).downloadUrl);
    }

    @Test(expected = JSONException.class)
    public void parseReleaseJson_throwsWhenTagNameMissing() throws Exception {
        GhosttyUpdateChecker.parseReleaseJson("{\"html_url\":\"https://example.com\"}");
    }

    @Test
    public void parseReleaseJson_fallsBackToReleasesPageWhenHtmlUrlBlank() throws Exception {
        GhosttyUpdateChecker.ReleaseInfo info =
            GhosttyUpdateChecker.parseReleaseJson("{\"tag_name\":\"v0.5.0\",\"html_url\":\"\"}");
        assertEquals(GhosttyUpdateChecker.RELEASES_PAGE_URL, info.htmlUrl);
        assertTrue(info.assets.isEmpty());
    }

    // --- pickDownloadUrl ---

    @Test
    public void pickDownloadUrl_matchesPreferredAbiInOrder() throws Exception {
        GhosttyUpdateChecker.ReleaseInfo info = GhosttyUpdateChecker.parseReleaseJson(SAMPLE_RELEASE_JSON);
        assertEquals("https://example.com/arm64.apk",
            GhosttyUpdateChecker.pickDownloadUrl(info, new String[]{"arm64-v8a", "armeabi-v7a"}));
        assertEquals("https://example.com/x86_64.apk",
            GhosttyUpdateChecker.pickDownloadUrl(info, new String[]{"x86_64", "x86"}));
    }

    @Test
    public void pickDownloadUrl_fallsBackToUniversalThenHtmlUrl() {
        List<GhosttyUpdateChecker.AssetInfo> withUniversal = Arrays.asList(
            new GhosttyUpdateChecker.AssetInfo("app-universal.apk", "https://example.com/universal.apk"),
            new GhosttyUpdateChecker.AssetInfo("SHA256SUMS.txt", "https://example.com/sums.txt")
        );
        GhosttyUpdateChecker.ReleaseInfo r1 =
            new GhosttyUpdateChecker.ReleaseInfo("v0.5.0", "https://example.com/rel", "", withUniversal);
        assertEquals("https://example.com/universal.apk",
            GhosttyUpdateChecker.pickDownloadUrl(r1, new String[]{"armeabi-v7a"}));

        GhosttyUpdateChecker.ReleaseInfo r2 =
            new GhosttyUpdateChecker.ReleaseInfo("v0.5.0", "https://example.com/rel", "", Collections.emptyList());
        assertEquals("https://example.com/rel",
            GhosttyUpdateChecker.pickDownloadUrl(r2, new String[]{"arm64-v8a"}));
        assertEquals("https://example.com/rel",
            GhosttyUpdateChecker.pickDownloadUrl(r2, null));
    }

    // --- formatUpdateMessage ---

    @Test
    public void formatUpdateMessage_truncatesVeryLongBody() {
        StringBuilder longBody = new StringBuilder();
        for (int i = 0; i < 700; i++) longBody.append('x');
        GhosttyUpdateChecker.ReleaseInfo r = new GhosttyUpdateChecker.ReleaseInfo(
            "v0.5.0", "https://example.com", longBody.toString(), Collections.emptyList());
        String msg = GhosttyUpdateChecker.formatUpdateMessage("v0.4.2", r);
        assertTrue(msg.startsWith("v0.4.2  →  v0.5.0"));
        assertTrue(msg.endsWith("..."));
        assertTrue(msg.length() < 560);
    }

    @Test
    public void formatUpdateMessage_handlesEmptyBodyAndEmptyCurrentTag() {
        GhosttyUpdateChecker.ReleaseInfo r = new GhosttyUpdateChecker.ReleaseInfo(
            "v0.5.0", "https://example.com", "", Collections.emptyList());
        String msg = GhosttyUpdateChecker.formatUpdateMessage("", r);
        assertTrue(msg.contains("Latest release: v0.5.0"));
        assertTrue(msg.contains("available"));
    }

    // --- End-to-end loopback HTTP tests ---

    @Test
    public void fetchLatestRelease_returnsParsedReleaseOn200() {
        respond("/ok", 200, SAMPLE_RELEASE_JSON);
        GhosttyUpdateChecker.FetchResult res =
            GhosttyUpdateChecker.fetchLatestRelease(baseUrl + "/ok", "v0.4.2");
        assertTrue(res.isSuccess());
        assertEquals(200, res.httpCode);
        assertNotNull(res.release);
        assertEquals("v0.5.0", res.release.tagName);
        assertEquals(3, res.release.assets.size());
    }

    @Test
    public void fetchLatestRelease_reportsHttp403RateLimit() {
        respond("/rate", 403, "{\"message\":\"rate limit exceeded\"}");
        GhosttyUpdateChecker.FetchResult res =
            GhosttyUpdateChecker.fetchLatestRelease(baseUrl + "/rate", "v0.4.2");
        assertFalse(res.isSuccess());
        assertEquals(403, res.httpCode);
        assertNull(res.release);
        assertEquals("HTTP 403", res.error);
    }

    @Test
    public void fetchLatestRelease_handlesMalformedJson() {
        respond("/badjson", 200, "{not-valid-json");
        GhosttyUpdateChecker.FetchResult res =
            GhosttyUpdateChecker.fetchLatestRelease(baseUrl + "/badjson", "v0.4.2");
        assertFalse(res.isSuccess());
        assertNull(res.release);
        assertNotNull(res.error);
        assertTrue(res.error.contains("Invalid release JSON"));
    }

    @Test
    public void fetchLatestRelease_handlesConnectionFailure() {
        stopServer();
        GhosttyUpdateChecker.FetchResult res =
            GhosttyUpdateChecker.fetchLatestRelease(baseUrl + "/ok", "v0.4.2");
        assertFalse(res.isSuccess());
        assertEquals(-1, res.httpCode);
        assertNull(res.release);
        assertNotNull(res.error);
    }
}
