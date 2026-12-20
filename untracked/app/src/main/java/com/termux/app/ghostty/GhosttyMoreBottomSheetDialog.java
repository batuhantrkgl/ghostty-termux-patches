package com.termux.app.ghostty;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.activities.HelpActivity;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.activity.ActivityUtils;
import com.termux.shared.data.DataUtils;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

/**
 * Redesigned Ghostty "More" actions {@link BottomSheetDialog}, replacing the plain
 * stock Android text-only {@code ContextMenu}.
 */
public final class GhosttyMoreBottomSheetDialog {

    private static final int ACCENT_COLOR = 0xFF7AA2F7;

    private final TermuxActivity mActivity;
    private final TermuxTerminalSessionActivityClient mSessionClient;
    private final TermuxTerminalViewClient mViewClient;
    private final TerminalView mTerminalView;
    private final TermuxAppSharedPreferences mPreferences;
    private final BottomSheetDialog mDialog;
    private final LinearLayout mContainer;

    public GhosttyMoreBottomSheetDialog(
        @NonNull TermuxActivity activity,
        @NonNull TermuxTerminalSessionActivityClient sessionClient,
        @NonNull TermuxTerminalViewClient viewClient,
        @NonNull TerminalView terminalView,
        @NonNull TermuxAppSharedPreferences preferences) {
        mActivity = activity;
        mSessionClient = sessionClient;
        mViewClient = viewClient;
        mTerminalView = terminalView;
        mPreferences = preferences;

        mDialog = new BottomSheetDialog(activity, R.style.Theme_Ghostty_BottomSheetDialog);
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_ghostty_more_bottom_sheet, null);
        mDialog.setContentView(view);
        GhosttySheetStyle.apply(mDialog, view, true);

        mContainer = view.findViewById(R.id.ghostty_more_container);
        populateSections();
    }

    public void show() {
        if (!mActivity.isFinishing()) {
            mDialog.show();
        }
    }

    private void populateSections() {
        float dp = mActivity.getResources().getDisplayMetrics().density;
        TerminalSession session = mActivity.getCurrentSession();
        boolean running = session != null && session.isRunning();
        boolean hasSelection = !DataUtils.isNullOrEmpty(mTerminalView.getStoredSelectedText());
        boolean autoFillEnabled = mTerminalView.isAutoFillEnabled();

        // Section 1: Selection & Share
        addSectionHeader("SELECTION & SHARE", dp, false);
        addActionRow(R.drawable.ic_tabler_check, "Select URL", null, true, dp, () -> mViewClient.showUrlSelection());
        addActionRow(R.drawable.ic_tabler_terminal_2, "Share Transcript", null, true, dp, () -> mViewClient.shareSessionTranscript());
        if (hasSelection) {
            addActionRow(R.drawable.ic_tabler_check, "Share Selected Text", null, true, dp, () -> mViewClient.shareSelectedText());
        }
        if (autoFillEnabled) {
            addActionRow(R.drawable.ic_tabler_settings, "Autofill Username", null, true, dp, () -> mTerminalView.requestAutoFillUsername());
            addActionRow(R.drawable.ic_tabler_settings, "Autofill Password", null, true, dp, () -> mTerminalView.requestAutoFillPassword());
        }

        // Section 2: Terminal
        addSectionHeader("TERMINAL", dp, true);
        addActionRow(R.drawable.ic_tabler_terminal_2, "Command Palette", "Fuzzy search actions, themes, profiles", true, dp, () -> mActivity.showCommandPalette());
        addActionRow(R.drawable.ic_tabler_check, "Find in Terminal", "Search visible output", true, dp, () -> mActivity.showFindBar());
        addActionRow(R.drawable.ic_tabler_terminal_2, "Reset Terminal", null, session != null, dp, () -> {
            if (session != null) mActivity.onResetTerminalSession(session);
        });
        String killSubtitle = running ? "PID " + session.getPid() : "Not running";
        addActionRow(R.drawable.ic_tabler_plus, "Kill Process", killSubtitle, running, dp, () -> {
            if (session != null) mActivity.showKillSessionDialog(session);
        });
        addToggleRow(R.drawable.ic_tabler_keyboard, "Keep Screen On", mPreferences.shouldKeepScreenOn(), dp, checked -> {
            mPreferences.setKeepScreenOn(checked);
            mTerminalView.setKeepScreenOn(checked);
        });
        addActionRow(R.drawable.ic_tabler_plus, "Sessions", "Switch or create session", true, dp, () -> mActivity.showSessionsSheet());

        // Section 3: App & Settings
        addSectionHeader("APP & SETTINGS", dp, true);
        addActionRow(R.drawable.ic_tabler_settings, "Ghostty Settings", "Themes, font, opacity", true, dp, () ->
            new GhosttySettingsBottomSheetDialog(mActivity, mSessionClient::checkForFontAndColors).show());
        addActionRow(R.drawable.ic_tabler_settings, "Termux Settings", null, true, dp, () ->
            ActivityUtils.startActivity(mActivity, new Intent(mActivity, SettingsActivity.class)));
        String verTag = GhosttyUpdateChecker.currentVersionTag();
        String updateSub = verTag.isEmpty() ? "Check GitHub Releases" : "Current: " + verTag;
        addActionRow(R.drawable.ic_tabler_package, "Check for Updates", updateSub, true, dp, () ->
            GhosttyUpdateChecker.checkNow(mActivity));
        addActionRow(R.drawable.ic_tabler_package, "Help", null, true, dp, () ->
            ActivityUtils.startActivity(mActivity, new Intent(mActivity, HelpActivity.class)));
    }

    private void addSectionHeader(@NonNull String title, float dp, boolean addTopGap) {
        TextView header = new TextView(mActivity);
        header.setText(title);
        header.setTextColor(ACCENT_COLOR);
        header.setTextSize(11f);
        header.setTypeface(null, android.graphics.Typeface.BOLD);
        header.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Math.round((addTopGap ? 14 : 2) * dp);
        lp.bottomMargin = Math.round(8 * dp);
        header.setLayoutParams(lp);
        mContainer.addView(header);
    }

    private void addActionRow(
        @DrawableRes int iconRes,
        @NonNull String title,
        @Nullable String subtitle,
        boolean enabled,
        float dp,
        @NonNull Runnable action) {
        LinearLayout row = makeRowContainer(dp);
        row.setAlpha(enabled ? 1f : 0.45f);
        row.addView(makeIcon(iconRes, dp));
        row.addView(makeTextColumn(title, subtitle));
        if (enabled) {
            row.setOnClickListener(v -> {
                mDialog.dismiss();
                action.run();
            });
        }
        mContainer.addView(row);
    }

    private interface ToggleListener {
        void onToggled(boolean checked);
    }

    private void addToggleRow(
        @DrawableRes int iconRes,
        @NonNull String title,
        boolean initialChecked,
        float dp,
        @NonNull ToggleListener listener) {
        LinearLayout row = makeRowContainer(dp);
        row.addView(makeIcon(iconRes, dp));
        row.addView(makeTextColumn(title, null));

        Switch toggle = new Switch(mActivity);
        toggle.setChecked(initialChecked);
        toggle.setOnCheckedChangeListener((btn, checked) -> listener.onToggled(checked));
        row.addView(toggle);

        row.setOnClickListener(v -> toggle.setChecked(!toggle.isChecked()));
        mContainer.addView(row);
    }

    @NonNull
    private LinearLayout makeRowContainer(float dp) {
        LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Math.round(12 * dp), Math.round(10 * dp), Math.round(12 * dp), Math.round(10 * dp));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(10 * dp);
        bg.setColor(0xFF1A1D24);
        row.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Math.round(6 * dp);
        row.setLayoutParams(lp);
        return row;
    }

    @NonNull
    private ImageView makeIcon(@DrawableRes int iconRes, float dp) {
        ImageView icon = new ImageView(mActivity);
        int size = Math.round(20 * dp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.setMarginEnd(Math.round(12 * dp));
        icon.setLayoutParams(lp);
        icon.setImageResource(iconRes);
        icon.setColorFilter(0xFF9AA5CE);
        return icon;
    }

    @NonNull
    private LinearLayout makeTextColumn(@NonNull String title, @Nullable String subtitle) {
        LinearLayout col = new LinearLayout(mActivity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tv = new TextView(mActivity);
        tv.setText(title);
        tv.setTextColor(0xFFF5F5F5);
        tv.setTextSize(14f);
        col.addView(tv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = new TextView(mActivity);
            sub.setText(subtitle);
            sub.setTextColor(0xFF8B95A7);
            sub.setTextSize(11.5f);
            col.addView(sub);
        }
        return col;
    }
}
