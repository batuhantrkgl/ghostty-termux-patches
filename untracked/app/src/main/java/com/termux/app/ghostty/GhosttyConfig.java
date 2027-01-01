package com.termux.app.ghostty;

import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.Configuration;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Parser and model for Ghostty configuration files ({@code ~/.config/ghostty/config})
 * and bundled/user Ghostty themes ({@code ghostty/themes/<name>}).
 */
public final class GhosttyConfig {

    public static final String ASSETS_THEMES_DIR = "ghostty/themes";
    public static final String CONFIG_SUBPATH = ".config/ghostty/config";
    public static final String THEMES_SUBPATH = ".config/ghostty/themes";

    public static final int DEFAULT_SCROLLBACK_LIMIT = 10000;
    public static final float DEFAULT_FONT_SIZE = 13.0f;
    public static final float DEFAULT_BACKGROUND_OPACITY = 1.0f;
    public static final int DEFAULT_BACKGROUND = 0xFF282C34;
    public static final int DEFAULT_FOREGROUND = 0xFFFFFFFF;
    public static final int DEFAULT_CURSOR_COLOR = 0xFFFFFFFF;
    public static final int DEFAULT_SURFACE_DARK = 0xFF21252B;

    public enum CursorStyle {
        BLOCK,
        BAR,
        UNDERLINE
    }

    /**
     * Resolves theme contents by theme name (e.g. from user themes dir or bundled assets).
     */
    public interface ThemeProvider {
        @Nullable
        String loadTheme(@NonNull String themeName) throws IOException;
    }

    @Nullable
    private String mTheme;
    @Nullable
    private String mFontFamily;
    private float mFontSize = DEFAULT_FONT_SIZE;
    @Nullable
    private Integer mBackground;
    @Nullable
    private Integer mForeground;
    @Nullable
    private Integer mCursorColor;
    @NonNull
    private CursorStyle mCursorStyle = CursorStyle.BLOCK;
    @Nullable
    private Boolean mCursorStyleBlink;
    @Nullable
    private Integer mSelectionBackground;
    @Nullable
    private Integer mSelectionForeground;
    private final Map<Integer, Integer> mPalette = new HashMap<>();
    private int mScrollbackLimit = DEFAULT_SCROLLBACK_LIMIT;
    private int mWindowPaddingX = 0;
    private int mWindowPaddingY = 0;
    private float mBackgroundOpacity = DEFAULT_BACKGROUND_OPACITY;
    private boolean mCopyOnSelect = false;

    public GhosttyConfig() {
    }

    /**
     * Resolves the default Ghostty config file path using {@code XDG_CONFIG_HOME}, {@code HOME},
     * or {@link TermuxConstants#TERMUX_HOME_DIR_PATH}.
     */
    @NonNull
    public static File getDefaultConfigFile() {
        String xdgConfigHome = System.getenv("XDG_CONFIG_HOME");
        if (xdgConfigHome != null && !xdgConfigHome.trim().isEmpty()) {
            return new File(xdgConfigHome.trim(), "ghostty/config");
        }
        return new File(getHomeDir(), CONFIG_SUBPATH);
    }

    /**
     * Resolves the user's Ghostty themes directory.
     */
    @NonNull
    public static File getUserThemesDir() {
        String xdgConfigHome = System.getenv("XDG_CONFIG_HOME");
        if (xdgConfigHome != null && !xdgConfigHome.trim().isEmpty()) {
            return new File(xdgConfigHome.trim(), "ghostty/themes");
        }
        return new File(getHomeDir(), THEMES_SUBPATH);
    }

    @NonNull
    private static String getHomeDir() {
        String envHome = System.getenv("HOME");
        if (envHome != null && !envHome.trim().isEmpty()) {
            return envHome.trim();
        }
        return TermuxConstants.TERMUX_HOME_DIR_PATH;
    }

    /**
     * Loads Ghostty config from the default config file and resolves any referenced theme from
     * the user's themes directory first, falling back to bundled {@code assets/ghostty/themes/}.
     */
    @NonNull
    public static GhosttyConfig load(@NonNull Context context) throws IOException {
        boolean isDarkMode = (context.getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO;
        ThemeProvider provider = createDefaultThemeProvider(context.getAssets(), getUserThemesDir());
        GhosttyConfig cfg = load(getDefaultConfigFile(), provider, isDarkMode);
        File colorsProps = TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE;
        if (colorsProps != null && colorsProps.isFile()) {
            try (InputStream in = new FileInputStream(colorsProps);
                 Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                GhosttyConfig termuxDefaults = parseTermuxColorsProperties(reader);
                termuxDefaults.applyOverridesFrom(cfg);
                return termuxDefaults;
            } catch (IOException ignored) {
            }
        }
        return cfg;
    }

    /**
     * Parses a Termux {@code colors.properties} file ({@code background}, {@code foreground},
     * {@code cursor}, {@code color0}..{@code color15}) as a {@link GhosttyConfig} base layer.
     */
    @NonNull
    public static GhosttyConfig parseTermuxColorsProperties(@NonNull Reader reader) throws IOException {
        GhosttyConfig cfg = new GhosttyConfig();
        BufferedReader br = (reader instanceof BufferedReader)
            ? (BufferedReader) reader
            : new BufferedReader(reader);
        String line;
        while ((line = br.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
            int sep = trimmed.indexOf('=');
            if (sep <= 0) sep = trimmed.indexOf(':');
            if (sep <= 0) continue;
            String key = trimmed.substring(0, sep).trim().toLowerCase(Locale.US);
            String value = stripQuotes(trimmed.substring(sep + 1).trim());
            Integer color = parseColorOrNull(value);
            if (color == null) continue;
            if ("background".equals(key)) {
                cfg.mBackground = color;
            } else if ("foreground".equals(key)) {
                cfg.mForeground = color;
            } else if ("cursor".equals(key)) {
                cfg.mCursorColor = color;
            } else if (key.startsWith("color")) {
                try {
                    int idx = Integer.parseInt(key.substring(5));
                    if (idx >= 0 && idx < 256) cfg.mPalette.put(idx, color);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return cfg;
    }

    /**
     * Loads Ghostty config from {@code configFile} (if it exists) and applies any referenced theme
     * using {@code themeProvider}.
     */
    @NonNull
    public static GhosttyConfig load(@Nullable File configFile,
                                     @Nullable ThemeProvider themeProvider,
                                     boolean isDarkMode) throws IOException {
        if (configFile == null || !configFile.isFile()) {
            return new GhosttyConfig();
        }
        try (InputStream in = new FileInputStream(configFile);
             Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return parse(reader, themeProvider, isDarkMode);
        }
    }

    /**
     * Creates a {@link ThemeProvider} that checks {@code userThemesDir} before {@code assets/ghostty/themes}.
     */
    @NonNull
    public static ThemeProvider createDefaultThemeProvider(@Nullable final AssetManager assets,
                                                           @Nullable final File userThemesDir) {
        return themeName -> {
            if (themeName.isEmpty() || themeName.contains("..") || themeName.contains("/") || themeName.contains("\\")) {
                return null;
            }
            if (userThemesDir != null) {
                File userTheme = new File(userThemesDir, themeName);
                if (userTheme.isFile()) {
                    try (InputStream in = new FileInputStream(userTheme)) {
                        return readAllUtf8(in);
                    }
                }
            }
            if (assets != null) {
                try (InputStream in = assets.open(ASSETS_THEMES_DIR + "/" + themeName)) {
                    return readAllUtf8(in);
                } catch (IOException ignored) {
                    return null;
                }
            }
            return null;
        };
    }

    @NonNull
    public static GhosttyConfig parse(@NonNull String content) throws IOException {
        return parse(new StringReader(content), null, true);
    }

    @NonNull
    public static GhosttyConfig parse(@NonNull String content,
                                      @Nullable ThemeProvider themeProvider,
                                      boolean isDarkMode) throws IOException {
        return parse(new StringReader(content), themeProvider, isDarkMode);
    }

    @NonNull
    public static GhosttyConfig parse(@NonNull Reader reader,
                                      @Nullable ThemeProvider themeProvider,
                                      boolean isDarkMode) throws IOException {
        GhosttyConfig mainConfig = new GhosttyConfig();
        parseInto(reader, mainConfig);

        String resolvedThemeName = resolveThemeName(mainConfig.mTheme, isDarkMode);
        if (resolvedThemeName != null && themeProvider != null) {
            String themeContent = themeProvider.loadTheme(resolvedThemeName);
            if (themeContent != null) {
                GhosttyConfig merged = new GhosttyConfig();
                parseInto(new StringReader(themeContent), merged);
                merged.applyOverridesFrom(mainConfig);
                return merged;
            }
        }
        return mainConfig;
    }

    private static void parseInto(@NonNull Reader reader, @NonNull GhosttyConfig target) throws IOException {
        BufferedReader br = (reader instanceof BufferedReader)
            ? (BufferedReader) reader
            : new BufferedReader(reader);
        String line;
        while ((line = br.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int eqIdx = trimmed.indexOf('=');
            if (eqIdx <= 0) {
                continue;
            }
            String key = trimmed.substring(0, eqIdx).trim();
            String value = stripQuotes(trimmed.substring(eqIdx + 1).trim());
            target.applyKeyValue(key, value);
        }
    }

    private void applyKeyValue(@NonNull String key, @NonNull String value) {
        switch (key) {
            case "theme":
                mTheme = value.isEmpty() ? null : value;
                break;
            case "font-family":
                mFontFamily = value.isEmpty() ? null : value;
                break;
            case "font-size": {
                Float parsed = parseFloatOrNull(value);
                if (parsed != null && parsed > 0f) {
                    mFontSize = parsed;
                }
                break;
            }
            case "background": {
                Integer color = parseColorOrNull(value);
                if (color != null) mBackground = color;
                break;
            }
            case "foreground": {
                Integer color = parseColorOrNull(value);
                if (color != null) mForeground = color;
                break;
            }
            case "cursor-color": {
                Integer color = parseColorOrNull(value);
                if (color != null) mCursorColor = color;
                break;
            }
            case "cursor-style":
                mCursorStyle = parseCursorStyle(value);
                break;
            case "cursor-style-blink": {
                Boolean bool = parseBooleanOrNull(value);
                if (bool != null) mCursorStyleBlink = bool;
                break;
            }
            case "selection-background": {
                Integer color = parseColorOrNull(value);
                if (color != null) mSelectionBackground = color;
                break;
            }
            case "selection-foreground": {
                Integer color = parseColorOrNull(value);
                if (color != null) mSelectionForeground = color;
                break;
            }
            case "palette":
                parsePaletteEntry(value);
                break;
            case "scrollback-limit": {
                Integer limit = parseIntOrNull(value);
                if (limit != null && limit >= 0) mScrollbackLimit = limit;
                break;
            }
            case "window-padding-x": {
                Integer padX = parseIntOrNull(value);
                if (padX != null && padX >= 0) mWindowPaddingX = padX;
                break;
            }
            case "window-padding-y": {
                Integer padY = parseIntOrNull(value);
                if (padY != null && padY >= 0) mWindowPaddingY = padY;
                break;
            }
            case "background-opacity": {
                Float opacity = parseFloatOrNull(value);
                if (opacity != null) {
                    mBackgroundOpacity = Math.max(0.0f, Math.min(1.0f, opacity));
                }
                break;
            }
            case "copy-on-select":
                if ("clipboard".equalsIgnoreCase(value)) {
                    mCopyOnSelect = true;
                } else {
                    Boolean bool = parseBooleanOrNull(value);
                    if (bool != null) mCopyOnSelect = bool;
                }
                break;
            default:
                // Ignore unsupported Ghostty keys gracefully.
                break;
        }
    }

    private void applyOverridesFrom(@NonNull GhosttyConfig override) {
        if (override.mTheme != null) mTheme = override.mTheme;
        if (override.mFontFamily != null) mFontFamily = override.mFontFamily;
        if (override.mFontSize != DEFAULT_FONT_SIZE) mFontSize = override.mFontSize;
        if (override.mBackground != null) mBackground = override.mBackground;
        if (override.mForeground != null) mForeground = override.mForeground;
        if (override.mCursorColor != null) mCursorColor = override.mCursorColor;
        if (override.mCursorStyle != CursorStyle.BLOCK) mCursorStyle = override.mCursorStyle;
        if (override.mCursorStyleBlink != null) mCursorStyleBlink = override.mCursorStyleBlink;
        if (override.mSelectionBackground != null) mSelectionBackground = override.mSelectionBackground;
        if (override.mSelectionForeground != null) mSelectionForeground = override.mSelectionForeground;
        if (!override.mPalette.isEmpty()) mPalette.putAll(override.mPalette);
        if (override.mScrollbackLimit != DEFAULT_SCROLLBACK_LIMIT) mScrollbackLimit = override.mScrollbackLimit;
        if (override.mWindowPaddingX != 0) mWindowPaddingX = override.mWindowPaddingX;
        if (override.mWindowPaddingY != 0) mWindowPaddingY = override.mWindowPaddingY;
        if (override.mBackgroundOpacity != DEFAULT_BACKGROUND_OPACITY) mBackgroundOpacity = override.mBackgroundOpacity;
        if (override.mCopyOnSelect) mCopyOnSelect = true;
    }

    private void parsePaletteEntry(@NonNull String value) {
        int eqIdx = value.indexOf('=');
        if (eqIdx <= 0) return;
        Integer index = parseIntOrNull(value.substring(0, eqIdx).trim());
        Integer color = parseColorOrNull(value.substring(eqIdx + 1).trim());
        if (index != null && color != null && index >= 0 && index <= 255) {
            mPalette.put(index, color);
        }
    }

    /**
     * Resolves {@code theme} specification, supporting both single names ({@code "Dracula"})
     * and conditional dark/light specs ({@code "dark:Catppuccin Mocha,light:Catppuccin Latte"}).
     */
    @Nullable
    public static String resolveThemeName(@Nullable String themeSpec, boolean isDarkMode) {
        if (themeSpec == null) return null;
        String trimmed = themeSpec.trim();
        if (trimmed.isEmpty()) return null;

        if (!trimmed.contains("dark:") && !trimmed.contains("light:")) {
            return trimmed;
        }

        String darkName = null;
        String lightName = null;
        for (String part : trimmed.split(",")) {
            String p = part.trim();
            if (p.startsWith("dark:")) {
                darkName = p.substring("dark:".length()).trim();
            } else if (p.startsWith("light:")) {
                lightName = p.substring("light:".length()).trim();
            }
        }
        String chosen = isDarkMode ? darkName : lightName;
        if (chosen != null && !chosen.isEmpty()) return chosen;
        return darkName != null ? darkName : lightName;
    }

    @Nullable
    public static Integer parseColorOrNull(@Nullable String raw) {
        if (raw == null) return null;
        String hex = raw.trim();
        if (hex.startsWith("#")) {
            hex = hex.substring(1);
        } else if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        if (hex.length() == 6) {
            try {
                int rgb = Integer.parseInt(hex, 16);
                return 0xFF000000 | rgb;
            } catch (NumberFormatException e) {
                return null;
            }
        } else if (hex.length() == 8) {
            try {
                return (int) Long.parseLong(hex, 16);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    @NonNull
    private static CursorStyle parseCursorStyle(@NonNull String value) {
        switch (value.toLowerCase(Locale.ROOT)) {
            case "bar":
                return CursorStyle.BAR;
            case "underline":
                return CursorStyle.UNDERLINE;
            case "block":
            default:
                return CursorStyle.BLOCK;
        }
    }

    @Nullable
    private static Boolean parseBooleanOrNull(@NonNull String value) {
        if ("true".equalsIgnoreCase(value)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(value)) return Boolean.FALSE;
        return null;
    }

    @Nullable
    private static Integer parseIntOrNull(@NonNull String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Nullable
    private static Float parseFloatOrNull(@NonNull String value) {
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @NonNull
    private static String stripQuotes(@NonNull String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    @NonNull
    private static String readAllUtf8(@NonNull InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    @Nullable
    public String getTheme() {
        return mTheme;
    }

    @Nullable
    public String getFontFamily() {
        return mFontFamily;
    }

    public float getFontSize() {
        return mFontSize;
    }

    @Nullable
    public Integer getBackground() {
        return mBackground;
    }

    @Nullable
    public Integer getForeground() {
        return mForeground;
    }

    @Nullable
    public Integer getCursorColor() {
        return mCursorColor;
    }

    @NonNull
    public CursorStyle getCursorStyle() {
        return mCursorStyle;
    }

    @Nullable
    public Boolean getCursorStyleBlink() {
        return mCursorStyleBlink;
    }

    @Nullable
    public Integer getSelectionBackground() {
        return mSelectionBackground;
    }

    @Nullable
    public Integer getSelectionForeground() {
        return mSelectionForeground;
    }

    @NonNull
    public Map<Integer, Integer> getPalette() {
        return Collections.unmodifiableMap(mPalette);
    }

    @Nullable
    public Integer getPaletteColor(int index) {
        return mPalette.get(index);
    }

    public int getScrollbackLimit() {
        return mScrollbackLimit;
    }

    public int getWindowPaddingX() {
        return mWindowPaddingX;
    }

    public int getWindowPaddingY() {
        return mWindowPaddingY;
    }

    public float getBackgroundOpacity() {
        return mBackgroundOpacity;
    }

    public boolean isCopyOnSelect() {
        return mCopyOnSelect;
    }
}
