package com.termux.app.ghostty;

import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ghostty Command Palette {@link BottomSheetDialog}: fuzzy search across actions,
 * themes (instant live switch), open sessions, and saved SSH/command profiles.
 */
public final class GhosttyCommandPaletteDialog {

    private static final class Entry {
        final String category;
        final String title;
        final String subtitle;
        final Runnable action;

        Entry(String category, String title, String subtitle, Runnable action) {
            this.category = category;
            this.title = title;
            this.subtitle = subtitle;
            this.action = action;
        }
    }

    private static final class ScoredEntry implements Comparable<ScoredEntry> {
        final Entry entry;
        final int score;

        ScoredEntry(Entry entry, int score) {
            this.entry = entry;
            this.score = score;
        }

        @Override
        public int compareTo(@NonNull ScoredEntry other) {
            return Integer.compare(other.score, this.score);
        }
    }

    private final TermuxActivity mActivity;
    private final TermuxTerminalSessionActivityClient mSessionClient;
    private final TermuxTerminalViewClient mViewClient;
    private final BottomSheetDialog mDialog;
    private final EditText mInput;
    private final LinearLayout mResults;
    private final List<Entry> mAllEntries = new ArrayList<>();
    private final GhosttyThemePalette mPalette;

    public GhosttyCommandPaletteDialog(
        @NonNull TermuxActivity activity,
        @NonNull TermuxTerminalSessionActivityClient sessionClient,
        @NonNull TermuxTerminalViewClient viewClient) {
        mActivity = activity;
        mSessionClient = sessionClient;
        mViewClient = viewClient;
        mPalette = GhosttySheetStyle.getActivePalette();

        mDialog = new BottomSheetDialog(activity, R.style.Theme_Ghostty_BottomSheetDialog);
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_ghostty_command_palette, null);
        mDialog.setContentView(view);
        GhosttySheetStyle.apply(mDialog, view, true);

        mInput = view.findViewById(R.id.ghostty_palette_input);
        mResults = view.findViewById(R.id.ghostty_palette_results);

        float dp = activity.getResources().getDisplayMetrics().density;
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setCornerRadius(12 * dp);
        inputBg.setColor(mPalette.card);
        inputBg.setStroke(Math.round(1 * dp), mPalette.border);
        mInput.setBackground(inputBg);
        mInput.setTextColor(mPalette.text);
        mInput.setHintTextColor(mPalette.mutedText);

        buildEntries();
        renderResults("");

        mInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderResults(s != null ? s.toString() : "");
            }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    public void show() {
        if (!mActivity.isFinishing()) {
            mDialog.show();
            mInput.requestFocus();
        }
    }

    private void buildEntries() {
        // Core actions
        mAllEntries.add(new Entry("ACTION", "New Session", "Open a fresh terminal session",
            () -> mSessionClient.addNewSession(false, null)));
        mAllEntries.add(new Entry("ACTION", "Sessions", "Switch, rename, or close sessions",
            mActivity::showSessionsSheet));
        mAllEntries.add(new Entry("ACTION", "Ghostty Settings", "Themes, font size, opacity, cursor",
            () -> new GhosttySettingsBottomSheetDialog(mActivity, mSessionClient::checkForFontAndColors).show()));
        mAllEntries.add(new Entry("ACTION", "Check for Updates", "Query GitHub Releases for newer build",
            () -> GhosttyUpdateChecker.checkNow(mActivity)));
        mAllEntries.add(new Entry("ACTION", "More Actions", "URLs, transcript, reset, kill process",
            mActivity::showMoreSheet));
        mAllEntries.add(new Entry("ACTION", "Find in Terminal", "Search visible output",
            mActivity::showFindBar));
        mAllEntries.add(new Entry("ACTION", "Toggle Keyboard", "Show or hide soft keyboard",
            mViewClient::onToggleSoftKeyboardRequest));
        mAllEntries.add(new Entry("ACTION", "Clear Screen", "Send clear to active session", () -> {
            TerminalSession s = mActivity.getCurrentSession();
            if (s != null && s.isRunning()) {
                byte[] cmd = "clear\n".getBytes(StandardCharsets.UTF_8);
                s.write(cmd, 0, cmd.length);
            }
        }));
        mAllEntries.add(new Entry("ACTION", "Reset Terminal", "Reset active terminal state", () -> {
            TerminalSession s = mActivity.getCurrentSession();
            if (s != null) mActivity.onResetTerminalSession(s);
        }));
        mAllEntries.add(new Entry("ACTION", "Edit Profiles", "Manage ~/.config/ghostty/profiles.conf", () -> {
            TerminalSession s = mActivity.getCurrentSession();
            if (s != null && s.isRunning()) {
                String path = GhosttyProfiles.getDefaultProfilesFile().getAbsolutePath();
                String cmd = "mkdir -p \"$(dirname '" + path + "')\" && ${EDITOR:-nano} '" + path + "'\n";
                byte[] bytes = cmd.getBytes(StandardCharsets.UTF_8);
                s.write(bytes, 0, bytes.length);
            }
        }));

        // Active sessions
        TermuxService service = mActivity.getTermuxService();
        if (service != null) {
            List<TermuxSession> sessions = service.getTermuxSessions();
            for (int i = 0; i < sessions.size(); i++) {
                final TerminalSession term = sessions.get(i).getTerminalSession();
                String title = !TextUtils.isEmpty(term.getTitle()) ? term.getTitle() : "Session " + (i + 1);
                String cwd = term.getCwd() != null ? term.getCwd() : "";
                mAllEntries.add(new Entry("SESSION", title, cwd, () -> mSessionClient.setCurrentSession(term)));
            }
        }

        // Bundled themes (1-tap live switch)
        try {
            String[] themes = mActivity.getAssets().list(GhosttyConfig.ASSETS_THEMES_DIR);
            if (themes != null) {
                for (final String name : themes) {
                    mAllEntries.add(new Entry("THEME", name, "Apply Ghostty theme", () -> {
                        try {
                            GhosttyConfigWriter.setKey(GhosttyConfig.getDefaultConfigFile(), "theme", name);
                            mSessionClient.checkForFontAndColors();
                        } catch (IOException e) {
                            Toast.makeText(mActivity, "Failed to switch theme: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    }));
                }
            }
        } catch (IOException ignored) {
        }

        // Saved SSH / Quick Command Profiles
        try {
            for (final GhosttyProfiles.Profile p : GhosttyProfiles.load(GhosttyProfiles.getDefaultProfilesFile())) {
                mAllEntries.add(new Entry("PROFILE", p.name, p.command, () -> {
                    mSessionClient.addNewSession(false, p.name);
                    TerminalSession s = mActivity.getCurrentSession();
                    if (s != null && s.isRunning()) {
                        byte[] bytes = (p.command + "\n").getBytes(StandardCharsets.UTF_8);
                        s.write(bytes, 0, bytes.length);
                    }
                }));
            }
        } catch (IOException ignored) {
        }
    }

    private void renderResults(@NonNull String query) {
        mResults.removeAllViews();
        List<ScoredEntry> matches = new ArrayList<>();
        for (Entry entry : mAllEntries) {
            int sTitle = GhosttyFuzzyMatcher.score(query, entry.title);
            int sSub = GhosttyFuzzyMatcher.score(query, entry.subtitle);
            int sCat = GhosttyFuzzyMatcher.score(query, entry.category);
            int best = Math.max(sTitle, Math.max(sSub, sCat));
            if (best >= 0) {
                matches.add(new ScoredEntry(entry, best));
            }
        }
        Collections.sort(matches);

        float dp = mActivity.getResources().getDisplayMetrics().density;
        int limit = Math.min(matches.size(), 25);
        for (int i = 0; i < limit; i++) {
            final Entry e = matches.get(i).entry;
            mResults.addView(makeResultRow(e, dp));
        }
        if (matches.isEmpty()) {
            TextView empty = new TextView(mActivity);
            empty.setText("No matching commands, themes, or sessions");
            empty.setTextColor(mPalette.mutedText);
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, Math.round(24 * dp), 0, Math.round(24 * dp));
            mResults.addView(empty);
        }
    }

    @NonNull
    private View makeResultRow(@NonNull final Entry entry, float dp) {
        LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Math.round(12 * dp), Math.round(10 * dp), Math.round(12 * dp), Math.round(10 * dp));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(10 * dp);
        bg.setColor(mPalette.card);
        row.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Math.round(6 * dp);
        row.setLayoutParams(lp);

        LinearLayout textCol = new LinearLayout(mActivity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(mActivity);
        title.setText(entry.title);
        title.setTextColor(mPalette.text);
        title.setTextSize(14f);
        title.setSingleLine(true);
        textCol.addView(title);

        if (!TextUtils.isEmpty(entry.subtitle)) {
            TextView sub = new TextView(mActivity);
            sub.setText(entry.subtitle);
            sub.setTextColor(mPalette.mutedText);
            sub.setTextSize(11.5f);
            sub.setSingleLine(true);
            textCol.addView(sub);
        }
        row.addView(textCol);

        TextView badge = new TextView(mActivity);
        badge.setText(entry.category);
        badge.setTextColor(mPalette.accent);
        badge.setTextSize(10f);
        badge.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        badge.setPadding(Math.round(8 * dp), 0, 0, 0);
        row.addView(badge);

        row.setOnClickListener(v -> {
            mDialog.dismiss();
            entry.action.run();
        });
        return row;
    }
}
