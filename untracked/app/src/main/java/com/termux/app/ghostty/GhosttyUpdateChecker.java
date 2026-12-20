package com.termux.app.ghostty;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.BuildConfig;
import com.termux.R;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * GitHub Releases update checker for Ghostty for Android.
 *
 * <ul>
 *   <li>Runs on both cold and warm starts (rate-limited to once every 12h after a <em>successful</em> check).</li>
 *   <li>Never updates {@code last_check_ms} on offline/HTTP errors so transient failures don't silence checks.</li>
 *   <li>Picks the best matching per-ABI APK asset from {@code Build.SUPPORTED_ABIS}.</li>
 *   <li>Supports manual checks from the More menu and Command Palette with clear Toast feedback.</li>
 * </ul>
 */
public final class GhosttyUpdateChecker {

    public static final String LATEST_RELEASE_API =
        "https://api.github.com/repos/batuhantrkgl/ghostty-termux-patches/releases/latest";
    public static final String RELEASES_PAGE_URL =
        "https://github.com/batuhantrkgl/ghostty-termux-patches/releases/latest";
    static final String PREFS_NAME = "ghostty_update_prefs";
    static final String KEY_LAST_CHECK_MS = "last_check_ms";
    static final String KEY_SKIPPED_TAG = "skipped_tag";
    public static final long CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L;

    public static final class AssetInfo {
        @NonNull public final String name;
        @NonNull public final String downloadUrl;

        public AssetInfo(@NonNull String name, @NonNull String downloadUrl) {
            this.name = name;
            this.downloadUrl = downloadUrl;
        }
    }

    public static final class ReleaseInfo {
        @NonNull public final String tagName;
        @NonNull public final String htmlUrl;
        @NonNull public final String body;
        @NonNull public final List<AssetInfo> assets;

        public ReleaseInfo(@NonNull String tagName,
                           @NonNull String htmlUrl,
                           @NonNull String body,
                           @NonNull List<AssetInfo> assets) {
            this.tagName = tagName;
            this.htmlUrl = htmlUrl;
            this.body = body;
            this.assets = assets;
        }
    }

    public static final class FetchResult {
        @Nullable public final ReleaseInfo release;
        public final int httpCode;
        @Nullable public final String error;

        private FetchResult(@Nullable ReleaseInfo release, int httpCode, @Nullable String error) {
            this.release = release;
            this.httpCode = httpCode;
            this.error = error;
        }

        public static FetchResult ok(@NonNull ReleaseInfo release) {
            return new FetchResult(release, 200, null);
        }

        public static FetchResult httpError(int code) {
            return new FetchResult(null, code, "HTTP " + code);
        }

        public static FetchResult failure(@NonNull String message) {
            return new FetchResult(null, -1, message);
        }

        public boolean isSuccess() {
            return release != null && httpCode == 200;
        }
    }

    private GhosttyUpdateChecker() {}

    /** Background startup check (respects 12h rate limit after success and skipped tag). */
    public static void checkIfDue(@NonNull Activity activity) {
        String current = currentVersionTag();
        if (current.isEmpty()) return;

        SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long last = prefs.getLong(KEY_LAST_CHECK_MS, 0L);
        long now = System.currentTimeMillis();
        if (!shouldAutoCheck(current, last, now, CHECK_INTERVAL_MS)) return;

        runCheck(activity, current, false);
    }

    /** Manual check (ignores 12h rate limit and skipped tag, shows status Toast). */
    public static void checkNow(@NonNull Activity activity) {
        Toast.makeText(activity, "Checking for updates...", Toast.LENGTH_SHORT).show();
        runCheck(activity, currentVersionTag(), true);
    }

    @NonNull
    public static String currentVersionTag() {
        String tag = BuildConfig.GHOSTTY_RELEASE_TAG;
        return tag != null ? tag.trim() : "";
    }

    /** Pure policy check: whether an automatic background check should fire. */
    public static boolean shouldAutoCheck(@Nullable String currentTag,
                                          long lastSuccessMs,
                                          long nowMs,
                                          long intervalMs) {
        if (currentTag == null || currentTag.trim().isEmpty()) return false;
        if (lastSuccessMs <= 0L) return true;
        if (nowMs < lastSuccessMs) return true; // Clock moved backwards; re-check safely.
        return (nowMs - lastSuccessMs) >= intervalMs;
    }

    /** Pure policy check: whether an update prompt should be displayed. */
    public static boolean shouldShowUpdate(@Nullable String currentTag,
                                           @Nullable String latestTag,
                                           @Nullable String skippedTag,
                                           boolean manual) {
        if (!isNewerVersion(currentTag, latestTag)) return false;
        if (!manual && skippedTag != null && skippedTag.trim().equalsIgnoreCase(latestTag.trim())) {
            return false;
        }
        return true;
    }

    /**
     * Returns true if {@code latestTag} is strictly newer than {@code currentTag}
     * using numeric major.minor.patch comparison (leading 'v'/'V' and pre-release ignored).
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
    public static int[] parseSemver(@Nullable String tag) {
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
                if (parts[i].isEmpty()) return null;
                int v = Integer.parseInt(parts[i]);
                if (v < 0) return null;
                out[i] = v;
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parses GitHub Releases {@code /releases/latest} JSON response into a {@link ReleaseInfo}. */
    @NonNull
    public static ReleaseInfo parseReleaseJson(@NonNull String json) throws JSONException {
        JSONObject obj = new JSONObject(json);
        String tagName = obj.optString("tag_name", "").trim();
        if (tagName.isEmpty()) {
            throw new JSONException("Missing tag_name in release JSON");
        }
        String htmlUrl = obj.optString("html_url", RELEASES_PAGE_URL).trim();
        if (htmlUrl.isEmpty()) htmlUrl = RELEASES_PAGE_URL;
        String body = obj.optString("body", "").trim();

        List<AssetInfo> assets = new ArrayList<>();
        JSONArray arr = obj.optJSONArray("assets");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "").trim();
                String dlUrl = a.optString("browser_download_url", "").trim();
                if (!name.isEmpty() && !dlUrl.isEmpty()) {
                    assets.add(new AssetInfo(name, dlUrl));
                }
            }
        }
        return new ReleaseInfo(tagName, htmlUrl, body, Collections.unmodifiableList(assets));
    }

    /**
     * Picks the best APK download URL for the device's {@code supportedAbis} order,
     * falling back to a universal APK, then the release's {@code htmlUrl}.
     */
    @NonNull
    public static String pickDownloadUrl(@NonNull ReleaseInfo release, @Nullable String[] supportedAbis) {
        if (supportedAbis != null) {
            for (String abi : supportedAbis) {
                if (abi == null || abi.trim().isEmpty()) continue;
                String needle = abi.trim().toLowerCase();
                for (AssetInfo asset : release.assets) {
                    String lower = asset.name.toLowerCase();
                    if (lower.endsWith(".apk") && lower.contains(needle)) {
                        return asset.downloadUrl;
                    }
                }
            }
        }
        for (AssetInfo asset : release.assets) {
            String lower = asset.name.toLowerCase();
            if (lower.endsWith(".apk") && lower.contains("universal")) {
                return asset.downloadUrl;
            }
        }
        return release.htmlUrl;
    }

    /** Formats a clean, bounded release summary for the update bottom sheet. */
    @NonNull
    public static String formatUpdateMessage(@Nullable String currentTag, @NonNull ReleaseInfo release) {
        StringBuilder sb = new StringBuilder();
        if (currentTag != null && !currentTag.trim().isEmpty()) {
            sb.append(currentTag.trim()).append("  →  ").append(release.tagName).append("\n\n");
        } else {
            sb.append("Latest release: ").append(release.tagName).append("\n\n");
        }
        String body = release.body.trim();
        if (body.isEmpty()) {
            sb.append("A new version of Ghostty for Android is available.");
        } else if (body.length() > 500) {
            sb.append(body, 0, 500).append("...");
        } else {
            sb.append(body);
        }
        return sb.toString();
    }

    /** Fetches and parses release metadata from {@code apiUrl}. Injectable for loopback HTTP tests. */
    @NonNull
    public static FetchResult fetchLatestRelease(@NonNull String apiUrl, @Nullable String currentTag) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(apiUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            String ver = (currentTag == null || currentTag.trim().isEmpty()) ? "dev" : currentTag.trim();
            conn.setRequestProperty("User-Agent", "GhosttyForAndroid/" + ver);

            int code = conn.getResponseCode();
            if (code != 200) {
                return FetchResult.httpError(code);
            }
            String json = readStream(conn.getInputStream());
            ReleaseInfo info = parseReleaseJson(json);
            return FetchResult.ok(info);
        } catch (JSONException e) {
            return FetchResult.failure("Invalid release JSON: " + e.getMessage());
        } catch (Exception e) {
            String msg = e.getMessage();
            return FetchResult.failure(msg != null && !msg.isEmpty() ? msg : e.getClass().getSimpleName());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void runCheck(@NonNull Activity activity, @NonNull String currentTag, boolean manual) {
        new Thread(() -> {
            FetchResult result = fetchLatestRelease(LATEST_RELEASE_API, currentTag);
            Handler main = new Handler(Looper.getMainLooper());
            if (!result.isSuccess() || result.release == null) {
                if (manual) {
                    String err = result.error != null ? result.error : "offline";
                    main.post(() -> {
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            Toast.makeText(activity, "Update check failed (" + err + ")", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
                return;
            }

            // Record success timestamp ONLY after HTTP 200 + valid JSON so failures don't lock out checks.
            SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply();

            ReleaseInfo latest = result.release;
            String skipped = prefs.getString(KEY_SKIPPED_TAG, "");
            if (!shouldShowUpdate(currentTag, latest.tagName, skipped, manual)) {
                if (manual) {
                    String shown = currentTag.isEmpty() ? latest.tagName : currentTag;
                    main.post(() -> {
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            Toast.makeText(activity, "Up to date (" + shown + ")", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
                return;
            }

            main.post(() -> showUpdateSheet(activity, currentTag, latest));
        }, "GhosttyUpdateChecker").start();
    }

    private static void showUpdateSheet(@NonNull Activity activity,
                                        @NonNull String currentTag,
                                        @NonNull ReleaseInfo release) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        GhosttyThemePalette p = GhosttySheetStyle.getActivePalette();
        float dp = activity.getResources().getDisplayMetrics().density;
        BottomSheetDialog dialog = new BottomSheetDialog(activity, R.style.Theme_Ghostty_BottomSheetDialog);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Math.round(20 * dp), Math.round(14 * dp), Math.round(20 * dp), Math.round(20 * dp));

        // Title
        TextView title = new TextView(activity);
        title.setText("Update Available: " + release.tagName);
        title.setTextColor(p.text);
        title.setTextSize(17f);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        // Scrollable release notes card
        ScrollView scroll = new ScrollView(activity);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollLp.topMargin = Math.round(12 * dp);
        scrollLp.bottomMargin = Math.round(16 * dp);
        scroll.setLayoutParams(scrollLp);

        TextView body = new TextView(activity);
        body.setText(formatUpdateMessage(currentTag, release));
        body.setTextColor(p.mutedText);
        body.setTextSize(13f);
        body.setLineSpacing(2 * dp, 1.15f);
        body.setPadding(Math.round(14 * dp), Math.round(12 * dp), Math.round(14 * dp), Math.round(12 * dp));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(12 * dp);
        cardBg.setColor(p.card);
        cardBg.setStroke(Math.round(1 * dp), p.border);
        body.setBackground(cardBg);
        scroll.addView(body);
        root.addView(scroll);

        // Primary Download pill
        String downloadUrl = pickDownloadUrl(release, Build.SUPPORTED_ABIS);
        TextView downloadBtn = makePillButton(activity, "Download APK", p.accent, 0xFF101318, dp);
        downloadBtn.setOnClickListener(v -> {
            dialog.dismiss();
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)));
            } catch (Exception e) {
                Toast.makeText(activity, "Could not open browser", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(downloadBtn);

        // Secondary row: Release Page | Skip | Later
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = Math.round(8 * dp);
        row.setLayoutParams(rowLp);

        TextView skipBtn = makePillButton(activity, "Skip " + release.tagName, p.card, p.mutedText, dp);
        LinearLayout.LayoutParams halfLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfLp.setMarginEnd(Math.round(6 * dp));
        skipBtn.setLayoutParams(halfLp);
        skipBtn.setOnClickListener(v -> {
            activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_SKIPPED_TAG, release.tagName).apply();
            dialog.dismiss();
        });

        TextView laterBtn = makePillButton(activity, "Later", p.card, p.text, dp);
        LinearLayout.LayoutParams halfLp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfLp2.setMarginStart(Math.round(6 * dp));
        laterBtn.setLayoutParams(halfLp2);
        laterBtn.setOnClickListener(v -> dialog.dismiss());

        row.addView(skipBtn);
        row.addView(laterBtn);
        root.addView(row);

        dialog.setContentView(root);
        GhosttySheetStyle.apply(dialog, root, true);
        dialog.show();
    }

    @NonNull
    private static TextView makePillButton(@NonNull Context ctx,
                                           @NonNull String label,
                                           int bgColor,
                                           int textColor,
                                           float dp) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Math.round(14 * dp), Math.round(12 * dp), Math.round(14 * dp), Math.round(12 * dp));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(12 * dp);
        bg.setColor(bgColor);
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tv.setLayoutParams(lp);
        return tv;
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
