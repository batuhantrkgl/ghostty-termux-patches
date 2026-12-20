package com.termux.app.ghostty;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Derived UI chrome colors computed from the active {@link GhosttyConfig} theme.
 * Used to tint status bar, navigation bar, Extra Keys, and all Ghostty BottomSheets
 * consistently across both dark and light themes (e.g. Catppuccin Latte).
 */
public final class GhosttyThemePalette {

    public final int background;
    public final int surface;
    public final int card;
    public final int border;
    public final int text;
    public final int mutedText;
    public final int accent;
    public final boolean isLight;

    private GhosttyThemePalette(
        int background,
        int surface,
        int card,
        int border,
        int text,
        int mutedText,
        int accent,
        boolean isLight) {
        this.background = background;
        this.surface = surface;
        this.card = card;
        this.border = border;
        this.text = text;
        this.mutedText = mutedText;
        this.accent = accent;
        this.isLight = isLight;
    }

    @NonNull
    public static GhosttyThemePalette fromConfig(@Nullable GhosttyConfig config) {
        int bg = (config != null && config.getBackground() != null)
            ? config.getBackground() : GhosttyConfig.DEFAULT_BACKGROUND;
        int fg = (config != null && config.getForeground() != null)
            ? config.getForeground() : GhosttyConfig.DEFAULT_FOREGROUND;
        int accent = (config != null && config.getPaletteColor(4) != null)
            ? config.getPaletteColor(4) : 0xFF7AA2F7;

        boolean light = isLightColor(bg);
        int surface = light ? blend(bg, 0xFFFFFFFF, 0.25f) : blend(bg, 0xFF000000, 0.30f);
        int card = blend(surface, fg, light ? 0.06f : 0.08f);
        int border = blend(surface, fg, light ? 0.14f : 0.16f);
        int muted = blend(surface, fg, 0.58f);
        return new GhosttyThemePalette(bg, surface, card, border, fg, muted, accent, light);
    }

    public static boolean isLightColor(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        double luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        return luminance > 0.55;
    }

    public static int blend(int base, int overlay, float ratio) {
        float clamped = Math.max(0f, Math.min(1f, ratio));
        float inv = 1f - clamped;
        int r = Math.round(((base >> 16) & 0xFF) * inv + ((overlay >> 16) & 0xFF) * clamped);
        int g = Math.round(((base >> 8) & 0xFF) * inv + ((overlay >> 8) & 0xFF) * clamped);
        int b = Math.round((base & 0xFF) * inv + (overlay & 0xFF) * clamped);
        return (0xFF << 24) | (r << 16) | (g << 8) | b;
    }
}
