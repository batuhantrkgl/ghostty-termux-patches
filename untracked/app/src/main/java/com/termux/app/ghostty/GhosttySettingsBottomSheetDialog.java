package com.termux.app.ghostty;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.activities.SettingsActivity;
import com.termux.shared.activity.ActivityUtils;
import com.termux.terminal.TerminalSession;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Live Ghostty configuration & theme picker {@link BottomSheetDialog}.
 * Updates only the modified keys in {@code ~/.config/ghostty/config} via
 * {@link GhosttyConfigWriter} and reloads immediately.
 */
public final class GhosttySettingsBottomSheetDialog {

    private static final int MIN_FONT_SIZE = 8;
    private static final int MIN_OPACITY_PCT = 30;
    private static final int ACCENT_COLOR = 0xFF7AA2F7;

    private final TermuxActivity mActivity;
    private final Runnable mOnConfigChanged;
    private final BottomSheetDialog mDialog;
    private final File mConfigFile;

    private final LinearLayout mThemeStrip;
    private final TextView mFontSizeValue;
    private final SeekBar mFontSizeSeek;
    private final TextView mOpacityValue;
    private final SeekBar mOpacitySeek;
    private final TextView mCursorBlock;
    private final TextView mCursorBar;
    private final TextView mCursorUnderline;
    private final Switch mCursorBlinkSwitch;
    private final Switch mCopyOnSelectSwitch;
    private final Switch mBootScriptsSwitch;
    private final TextView mFontMono;
    private final TextView mFontSans;
    private final TextView mFontSerif;

    private String mSelectedTheme;
    private String mSelectedFontFamily = "monospace";
    private GhosttyConfig.CursorStyle mSelectedCursorStyle = GhosttyConfig.CursorStyle.BLOCK;

    public GhosttySettingsBottomSheetDialog(@NonNull TermuxActivity activity, @NonNull Runnable onConfigChanged) {
        mActivity = activity;
        mOnConfigChanged = onConfigChanged;
        mConfigFile = GhosttyConfig.getDefaultConfigFile();

        mDialog = new BottomSheetDialog(activity, R.style.Theme_Ghostty_BottomSheetDialog);
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_ghostty_settings_bottom_sheet, null);
        mDialog.setContentView(view);
        GhosttySheetStyle.apply(mDialog, view, true);

        mThemeStrip = view.findViewById(R.id.ghostty_theme_strip);
        mFontSizeValue = view.findViewById(R.id.ghostty_font_size_value);
        mFontSizeSeek = view.findViewById(R.id.ghostty_font_size_seek);
        mOpacityValue = view.findViewById(R.id.ghostty_opacity_value);
        mOpacitySeek = view.findViewById(R.id.ghostty_opacity_seek);
        mCursorBlock = view.findViewById(R.id.ghostty_cursor_block);
        mCursorBar = view.findViewById(R.id.ghostty_cursor_bar);
        mCursorUnderline = view.findViewById(R.id.ghostty_cursor_underline);
        mCursorBlinkSwitch = view.findViewById(R.id.ghostty_cursor_blink_switch);
        mCopyOnSelectSwitch = view.findViewById(R.id.ghostty_copy_on_select_switch);
        mBootScriptsSwitch = view.findViewById(R.id.ghostty_boot_scripts_switch);
        mFontMono = view.findViewById(R.id.ghostty_font_mono);
        mFontSans = view.findViewById(R.id.ghostty_font_sans);
        mFontSerif = view.findViewById(R.id.ghostty_font_serif);

        applyAccentTints();

        GhosttyConfig current = loadCurrentConfig();
        bindInitialState(current);
        populateThemeStrip();
        wireListeners();

        view.findViewById(R.id.ghostty_btn_open_config).setOnClickListener(v -> openRawConfig());
        view.findViewById(R.id.ghostty_btn_termux_settings).setOnClickListener(v -> {
            mDialog.dismiss();
            ActivityUtils.startActivity(mActivity, new Intent(mActivity, SettingsActivity.class));
        });
    }

    public void show() {
        if (!mActivity.isFinishing()) {
            mDialog.show();
        }
    }

    @NonNull
    private GhosttyConfig loadCurrentConfig() {
        try {
            return GhosttyConfig.load(mActivity);
        } catch (IOException e) {
            return new GhosttyConfig();
        }
    }

    private void bindInitialState(@NonNull GhosttyConfig config) {
        mSelectedTheme = config.getTheme();

        int fontSize = Math.max(MIN_FONT_SIZE, Math.min(28, Math.round(config.getFontSize())));
        mFontSizeSeek.setProgress(fontSize - MIN_FONT_SIZE);
        mFontSizeValue.setText(fontSize + " pt");

        int opacityPct = Math.max(MIN_OPACITY_PCT, Math.min(100, Math.round(config.getBackgroundOpacity() * 100f)));
        mOpacitySeek.setProgress(opacityPct - MIN_OPACITY_PCT);
        mOpacityValue.setText(opacityPct + "%");

        mSelectedCursorStyle = config.getCursorStyle();
        updateCursorButtons();

        mCursorBlinkSwitch.setChecked(Boolean.TRUE.equals(config.getCursorStyleBlink()));
        mCopyOnSelectSwitch.setChecked(config.isCopyOnSelect());
        mBootScriptsSwitch.setChecked(GhosttyBootRunner.isBootEnabled(mActivity));
        mSelectedFontFamily = config.getFontFamily() != null ? config.getFontFamily() : "monospace";
        updateFontButtons();
    }

    private void populateThemeStrip() {
        mThemeStrip.removeAllViews();
        GhosttyConfig.ThemeProvider provider = GhosttyConfig.createDefaultThemeProvider(
            mActivity.getAssets(), GhosttyConfig.getUserThemesDir());

        for (String themeName : listAvailableThemes()) {
            int bg = GhosttyConfig.DEFAULT_BACKGROUND;
            int fg = GhosttyConfig.DEFAULT_FOREGROUND;
            try {
                String content = provider.loadTheme(themeName);
                if (content != null) {
                    GhosttyConfig parsed = GhosttyConfig.parse(content);
                    if (parsed.getBackground() != null) bg = parsed.getBackground();
                    if (parsed.getForeground() != null) fg = parsed.getForeground();
                }
            } catch (IOException ignored) {
            }

            View chip = createThemeChip(themeName, bg, fg, themeName.equals(mSelectedTheme));
            mThemeStrip.addView(chip);
        }
    }

    @NonNull
    private List<String> listAvailableThemes() {
        Set<String> names = new LinkedHashSet<>();
        try {
            String[] assets = mActivity.getAssets().list(GhosttyConfig.ASSETS_THEMES_DIR);
            if (assets != null) {
                for (String a : assets) {
                    if (a != null && !a.trim().isEmpty()) names.add(a);
                }
            }
        } catch (IOException ignored) {
        }
        File userDir = GhosttyConfig.getUserThemesDir();
        if (userDir.isDirectory()) {
            File[] files = userDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile()) names.add(f.getName());
                }
            }
        }
        return new ArrayList<>(names);
    }

    @NonNull
    private View createThemeChip(@NonNull final String themeName, int bgColor, int fgColor, boolean selected) {
        float dp = mActivity.getResources().getDisplayMetrics().density;
        LinearLayout chip = new LinearLayout(mActivity);
        chip.setOrientation(LinearLayout.VERTICAL);
        chip.setGravity(Gravity.CENTER_HORIZONTAL);
        chip.setPadding(Math.round(10 * dp), Math.round(8 * dp), Math.round(10 * dp), Math.round(8 * dp));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(12 * dp);
        cardBg.setColor(0xFF1E222A);
        cardBg.setStroke(Math.round((selected ? 2 : 1) * dp), selected ? ACCENT_COLOR : 0xFF333945);
        chip.setBackground(cardBg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Math.round(8 * dp));
        chip.setLayoutParams(lp);

        // Dual swatch (bg + fg)
        LinearLayout swatchRow = new LinearLayout(mActivity);
        swatchRow.setOrientation(LinearLayout.HORIZONTAL);
        swatchRow.addView(makeSwatchDot(bgColor, dp, 4));
        swatchRow.addView(makeSwatchDot(fgColor, dp, 0));
        chip.addView(swatchRow);

        TextView label = new TextView(mActivity);
        label.setText(themeName);
        label.setTextColor(selected ? 0xFFFFFFFF : 0xFFCBD5E1);
        label.setTextSize(11f);
        label.setPadding(0, Math.round(6 * dp), 0, 0);
        chip.addView(label);

        chip.setOnClickListener(v -> {
            mSelectedTheme = themeName;
            persistAndReload("theme", themeName);
            populateThemeStrip();
        });
        return chip;
    }

    @NonNull
    private View makeSwatchDot(int color, float dp, int marginEndDp) {
        View dot = new View(mActivity);
        int size = Math.round(16 * dp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.setMarginEnd(Math.round(marginEndDp * dp));
        dot.setLayoutParams(lp);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        gd.setStroke(Math.round(1 * dp), 0x44FFFFFF);
        dot.setBackground(gd);
        return dot;
    }

    private void wireListeners() {
        mFontSizeSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pt = MIN_FONT_SIZE + progress;
                mFontSizeValue.setText(pt + " pt");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                int pt = MIN_FONT_SIZE + seekBar.getProgress();
                persistAndReload("font-size", String.valueOf(pt));
            }
        });

        mOpacitySeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pct = MIN_OPACITY_PCT + progress;
                mOpacityValue.setText(pct + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                float opacity = (MIN_OPACITY_PCT + seekBar.getProgress()) / 100f;
                persistAndReload("background-opacity", String.format(Locale.US, "%.2f", opacity));
            }
        });

        mCursorBlock.setOnClickListener(v -> selectCursorStyle(GhosttyConfig.CursorStyle.BLOCK, "block"));
        mCursorBar.setOnClickListener(v -> selectCursorStyle(GhosttyConfig.CursorStyle.BAR, "bar"));
        mCursorUnderline.setOnClickListener(v -> selectCursorStyle(GhosttyConfig.CursorStyle.UNDERLINE, "underline"));

        mCursorBlinkSwitch.setOnCheckedChangeListener((btn, checked) ->
            persistAndReload("cursor-style-blink", checked ? "true" : "false"));

        mCopyOnSelectSwitch.setOnCheckedChangeListener((btn, checked) ->
            persistAndReload("copy-on-select", checked ? "true" : "false"));

        mBootScriptsSwitch.setOnCheckedChangeListener((btn, checked) ->
            GhosttyBootRunner.setBootEnabled(mActivity, checked));

        mFontMono.setOnClickListener(v -> selectFontFamily("monospace"));
        mFontSans.setOnClickListener(v -> selectFontFamily("sans-serif"));
        mFontSerif.setOnClickListener(v -> selectFontFamily("serif"));
    }

    private void selectFontFamily(@NonNull String family) {
        mSelectedFontFamily = family;
        updateFontButtons();
        persistAndReload("font-family", family);
    }

    private void updateFontButtons() {
        styleCursorButton(mFontMono, "monospace".equalsIgnoreCase(mSelectedFontFamily));
        styleCursorButton(mFontSans, "sans-serif".equalsIgnoreCase(mSelectedFontFamily));
        styleCursorButton(mFontSerif, "serif".equalsIgnoreCase(mSelectedFontFamily));
    }

    private void applyAccentTints() {
        ColorStateList accent = ColorStateList.valueOf(ACCENT_COLOR);
        ColorStateList trackBg = ColorStateList.valueOf(0xFF333945);
        mFontSizeSeek.setProgressTintList(accent);
        mFontSizeSeek.setThumbTintList(accent);
        mFontSizeSeek.setProgressBackgroundTintList(trackBg);
        mOpacitySeek.setProgressTintList(accent);
        mOpacitySeek.setThumbTintList(accent);
        mOpacitySeek.setProgressBackgroundTintList(trackBg);

        int[][] states = new int[][] {
            new int[] { android.R.attr.state_checked },
            new int[] {}
        };
        ColorStateList switchThumb = new ColorStateList(states, new int[] { ACCENT_COLOR, 0xFFCBD5E1 });
        ColorStateList switchTrack = new ColorStateList(states, new int[] { 0x667AA2F7, 0xFF3B4261 });
        for (Switch sw : new Switch[] { mCursorBlinkSwitch, mCopyOnSelectSwitch, mBootScriptsSwitch }) {
            sw.setThumbTintList(switchThumb);
            sw.setTrackTintList(switchTrack);
        }
    }

    private void selectCursorStyle(@NonNull GhosttyConfig.CursorStyle style, @NonNull String value) {
        mSelectedCursorStyle = style;
        updateCursorButtons();
        persistAndReload("cursor-style", value);
    }

    private void updateCursorButtons() {
        styleCursorButton(mCursorBlock, mSelectedCursorStyle == GhosttyConfig.CursorStyle.BLOCK);
        styleCursorButton(mCursorBar, mSelectedCursorStyle == GhosttyConfig.CursorStyle.BAR);
        styleCursorButton(mCursorUnderline, mSelectedCursorStyle == GhosttyConfig.CursorStyle.UNDERLINE);
    }

    private void styleCursorButton(@NonNull TextView btn, boolean active) {
        btn.setBackgroundResource(active ? R.drawable.bg_pill_primary : R.drawable.bg_pill_secondary);
        btn.setTextColor(active ? 0xFF141414 : 0xFFF5F5F5);
    }

    private void persistAndReload(@NonNull String key, @Nullable String value) {
        try {
            GhosttyConfigWriter.setKey(mConfigFile, key, value);
            mOnConfigChanged.run();
        } catch (IOException e) {
            Toast.makeText(mActivity, "Failed to save config: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openRawConfig() {
        mDialog.dismiss();
        TerminalSession session = mActivity.getCurrentSession();
        if (session != null && session.isRunning()) {
            String cmd = "mkdir -p \"$(dirname '" + mConfigFile.getAbsolutePath() + "')\" && "
                + "${EDITOR:-nano} '" + mConfigFile.getAbsolutePath() + "'\n";
            byte[] bytes = cmd.getBytes(StandardCharsets.UTF_8);
            session.write(bytes, 0, bytes.length);
        } else {
            Toast.makeText(mActivity, "Config: " + mConfigFile.getAbsolutePath(), Toast.LENGTH_LONG).show();
        }
    }
}
