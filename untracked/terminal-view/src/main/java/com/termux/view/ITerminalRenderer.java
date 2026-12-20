package com.termux.view;

import android.graphics.Canvas;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

/**
 * Abstraction for terminal surface rendering (Canvas now, GLES/Vulkan later).
 */
public interface ITerminalRenderer {

    float getFontWidth();

    int getFontLineSpacing();

    default void setPadding(int paddingX, int paddingY) {}

    default void setBackgroundOpacity(float opacity) {}

    default void setThemeColors(
        Integer background,
        Integer foreground,
        Integer cursorColor,
        Integer selectionBackground,
        Integer selectionForeground,
        int[] paletteOverrides) {}

    default void setCursorStyleOverride(Integer cursorStyle, Boolean cursorBlink) {}

    void render(
        TerminalSession session,
        TerminalEmulator emulator,
        Canvas canvas,
        int topRow,
        int selectionY1,
        int selectionY2,
        int selectionX1,
        int selectionX2,
        boolean cursorBlinkState);
}
