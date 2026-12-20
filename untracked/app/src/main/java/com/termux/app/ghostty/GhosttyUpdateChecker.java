package com.termux.app.ghostty;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.BuildConfig;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight, zero-dependency GitHub Releases update checker for Ghostty for Android.
 * Checks at most once every 12 hours on background startup, never blocks the UI thread,
 * and silently ignores offline/rate-limit errors.
 */
public final class GhosttyUpdateChecker {

    private static final String LATEST_RELEASE_API =
        "https://api.github.com/repos/batuhantrkgl/ghostty-termux-patches/releases/latest";
    private static final String PREFS_NAME = "ghostty_update_prefs";
    private static final String KEY_LAST_CHECK_MS = "last_check_ms";
    private static final String KEY_SKIPPED_TAG = "skipped_tag";
    private static final long CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L;

    private GhosttyUpdateChecker() {}

    /** Background startup check (respects 12h rate limit and skipped tag). */
    public static void checkIfDue(@NonNull Activity activity) {
        String current = currentVersionTag();
        if (current.isEmpty()) return; // Dev build without RELEASE_TAG; skip auto-check.

        SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long last = prefs.getLong(KEY_LAST_CHECK_MS, 0L);
        long now = System.currentTimeMillis();
        if (now - last < CHECK_INTERVAL_MS) return;

        prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply();
        runCheck(activity, current, false);
    }

    /** Manual check (ignores 12h rate limit and skipped tag). */
    public static void checkNow(@NonNull Activity activity) {
        runCheck(activity, currentVersionTag(), true);
    }

    @NonNull
    public static String currentVersionTag() {
        String tag = BuildConfig.GHOSTTY_RELEASE_TAG;
        return tag != null ? tag.trim() : "";
    }

    /**
     * Returns true if {@code latestTag} is strictly newer than {@code currentTag}
     * using simple numeric major.minor.patch comparison (leading 'v' ignored).
     */
    public static boolean isNewerVersion(@Nullable String currentTag, @Nullable String latestTag) {
        int[] cur = parseSemver(currentTag);
        int[] lat = parseSemver(latestTag);
        if (lat == null) return false;
        if (cur == null) return true;
        for (int i = 0; i < 3; i++) {
            if (lat[i] != cur[i]) return lat[i] > cur[i];
        }
        return false;
    }

    @Nullable
    static int[] parseSemver(@Nullable String tag) {
        if (tag == null) return null;
        String s = tag.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        int plus = s.indexOf('+');
        if (plus >= 0) s = s.substring(0, plus);
        String[] parts = s.split("\\.");
        if (parts.length < 2 || parts.length > 3) return null;
        int[] out = {0, 0, 0};
        try {
            for (int i = 0; i < parts.length; i++) {
                int v = Integer.parseInt(parts[i]);
                if (v < 0) return null;
                out[i] = v;
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void runCheck(@NonNull Activity activity, @NonNull String currentTag, boolean manual) {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(LATEST_RELEASE_API);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "GhosttyForAndroid/" + (currentTag.isEmpty() ? "dev" : currentTag));

                if (conn.getResponseCode() != 200) return;

                String json = readStream(conn.getInputStream());
                JSONObject obj = new JSONObject(json);
                final String latestTag = obj.optString("tag_name", "").trim();
                final String htmlUrl = obj.optString("html_url", "https://github.com/batuhantrkgl/ghostty-termux-patches/releases/latest");
                final String body = obj.optString("body", "").trim();

                if (latestTag.isEmpty() || !isNewerVersion(currentTag, latestTag)) return;

                SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                if (!manual && latestTag.equals(prefs.getString(KEY_SKIPPED_TAG, ""))) return;

                new Handler(Looper.getMainLooper()).post(() -> showUpdateDialog(activity, currentTag, latestTag, htmlUrl, body));
            } catch (Exception ignored) {
                // Silent failure when offline or rate-limited.
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "GhosttyUpdateChecker").start();
    }

    private static void showUpdateDialog(@NonNull Activity activity,
                                         @NonNull String currentTag,
                                         @NonNull String latestTag,
                                         @NonNull String htmlUrl,
                                         @NonNull String body) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        String summary = body.length() > 400 ? body.substring(0, 400) + "..." : body;
        StringBuilder msg = new StringBuilder();
        if (!currentTag.isEmpty()) {
            msg.append("Current: ").append(currentTag).append("  →  Latest: ").append(latestTag).append("\n\n");
        } else {
            msg.append("Latest: ").append(latestTag).append("\n\n");
        }
        msg.append(summary.isEmpty() ? "A new version of Ghostty for Android is available." : summary);

        new AlertDialog.Builder(activity)
            .setTitle("Update available: " + latestTag)
            .setMessage(msg.toString())
            .setPositiveButton("Download", (d, w) -> {
                try {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(htmlUrl)));
                } catch (Exception ignored) {}
            })
            .setNeutralButton("Skip", (d, w) ->
                activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_SKIPPED_TAG, latestTag).apply())
            .setNegativeButton("Later", null)
            .show();
    }

    private static String readStream(@NonNull InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
