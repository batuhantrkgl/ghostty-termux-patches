package com.termux.terminal;

import android.view.KeyEvent;

/**
 * Translates Android {@link KeyEvent} keycodes and modifiers into {@code GhosttyKey} enum
 * values and encodes them via {@link GhosttyTerminalBackend#encodeKey}.
 */
public final class GhosttyKeyMapper {

    private GhosttyKeyMapper() {}

    // Subset of GhosttyKey enum values from include/ghostty/vt/key/event.h
    private static final int GHOSTTY_KEY_UNIDENTIFIED = 0;
    private static final int GHOSTTY_KEY_BACKQUOTE = 1;
    private static final int GHOSTTY_KEY_BACKSLASH = 2;
    private static final int GHOSTTY_KEY_BRACKET_LEFT = 3;
    private static final int GHOSTTY_KEY_BRACKET_RIGHT = 4;
    private static final int GHOSTTY_KEY_COMMA = 5;
    private static final int GHOSTTY_KEY_DIGIT_0 = 6;
    private static final int GHOSTTY_KEY_EQUAL = 16;
    private static final int GHOSTTY_KEY_A = 20;
    private static final int GHOSTTY_KEY_MINUS = 46;
    private static final int GHOSTTY_KEY_PERIOD = 47;
    private static final int GHOSTTY_KEY_QUOTE = 48;
    private static final int GHOSTTY_KEY_SEMICOLON = 49;
    private static final int GHOSTTY_KEY_SLASH = 50;
    private static final int GHOSTTY_KEY_ALT_LEFT = 51;
    private static final int GHOSTTY_KEY_ALT_RIGHT = 52;
    private static final int GHOSTTY_KEY_BACKSPACE = 53;
    private static final int GHOSTTY_KEY_CAPS_LOCK = 54;
    private static final int GHOSTTY_KEY_CONTROL_LEFT = 56;
    private static final int GHOSTTY_KEY_CONTROL_RIGHT = 57;
    private static final int GHOSTTY_KEY_ENTER = 58;
    private static final int GHOSTTY_KEY_META_LEFT = 59;
    private static final int GHOSTTY_KEY_META_RIGHT = 60;
    private static final int GHOSTTY_KEY_SHIFT_LEFT = 61;
    private static final int GHOSTTY_KEY_SHIFT_RIGHT = 62;
    private static final int GHOSTTY_KEY_SPACE = 63;
    private static final int GHOSTTY_KEY_TAB = 64;
    private static final int GHOSTTY_KEY_DELETE = 68;
    private static final int GHOSTTY_KEY_END = 69;
    private static final int GHOSTTY_KEY_HOME = 71;
    private static final int GHOSTTY_KEY_INSERT = 72;
    private static final int GHOSTTY_KEY_PAGE_DOWN = 73;
    private static final int GHOSTTY_KEY_PAGE_UP = 74;
    private static final int GHOSTTY_KEY_ARROW_DOWN = 75;
    private static final int GHOSTTY_KEY_ARROW_LEFT = 76;
    private static final int GHOSTTY_KEY_ARROW_RIGHT = 77;
    private static final int GHOSTTY_KEY_ARROW_UP = 78;
    private static final int GHOSTTY_KEY_NUM_LOCK = 79;
    private static final int GHOSTTY_KEY_NUMPAD_0 = 80;
    private static final int GHOSTTY_KEY_NUMPAD_ADD = 90;
    private static final int GHOSTTY_KEY_NUMPAD_COMMA = 94;
    private static final int GHOSTTY_KEY_NUMPAD_DECIMAL = 95;
    private static final int GHOSTTY_KEY_NUMPAD_DIVIDE = 96;
    private static final int GHOSTTY_KEY_NUMPAD_ENTER = 97;
    private static final int GHOSTTY_KEY_NUMPAD_EQUAL = 98;
    private static final int GHOSTTY_KEY_NUMPAD_MULTIPLY = 104;
    private static final int GHOSTTY_KEY_NUMPAD_SUBTRACT = 107;
    private static final int GHOSTTY_KEY_ESCAPE = 120;
    private static final int GHOSTTY_KEY_F1 = 121;

    public static int mapAndroidKeyCode(int androidKeyCode) {
        if (androidKeyCode >= KeyEvent.KEYCODE_A && androidKeyCode <= KeyEvent.KEYCODE_Z) {
            return GHOSTTY_KEY_A + (androidKeyCode - KeyEvent.KEYCODE_A);
        }
        if (androidKeyCode >= KeyEvent.KEYCODE_0 && androidKeyCode <= KeyEvent.KEYCODE_9) {
            return GHOSTTY_KEY_DIGIT_0 + (androidKeyCode - KeyEvent.KEYCODE_0);
        }
        if (androidKeyCode >= KeyEvent.KEYCODE_F1 && androidKeyCode <= KeyEvent.KEYCODE_F12) {
            return GHOSTTY_KEY_F1 + (androidKeyCode - KeyEvent.KEYCODE_F1);
        }
        if (androidKeyCode >= KeyEvent.KEYCODE_NUMPAD_0 && androidKeyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return GHOSTTY_KEY_NUMPAD_0 + (androidKeyCode - KeyEvent.KEYCODE_NUMPAD_0);
        }
        switch (androidKeyCode) {
            case KeyEvent.KEYCODE_ENTER: return GHOSTTY_KEY_ENTER;
            case KeyEvent.KEYCODE_DEL: return GHOSTTY_KEY_BACKSPACE;
            case KeyEvent.KEYCODE_FORWARD_DEL: return GHOSTTY_KEY_DELETE;
            case KeyEvent.KEYCODE_TAB: return GHOSTTY_KEY_TAB;
            case KeyEvent.KEYCODE_SPACE: return GHOSTTY_KEY_SPACE;
            case KeyEvent.KEYCODE_ESCAPE: return GHOSTTY_KEY_ESCAPE;
            case KeyEvent.KEYCODE_DPAD_UP: return GHOSTTY_KEY_ARROW_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return GHOSTTY_KEY_ARROW_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return GHOSTTY_KEY_ARROW_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return GHOSTTY_KEY_ARROW_RIGHT;
            case KeyEvent.KEYCODE_MOVE_HOME: return GHOSTTY_KEY_HOME;
            case KeyEvent.KEYCODE_MOVE_END: return GHOSTTY_KEY_END;
            case KeyEvent.KEYCODE_PAGE_UP: return GHOSTTY_KEY_PAGE_UP;
            case KeyEvent.KEYCODE_PAGE_DOWN: return GHOSTTY_KEY_PAGE_DOWN;
            case KeyEvent.KEYCODE_INSERT: return GHOSTTY_KEY_INSERT;
            case KeyEvent.KEYCODE_GRAVE: return GHOSTTY_KEY_BACKQUOTE;
            case KeyEvent.KEYCODE_MINUS: return GHOSTTY_KEY_MINUS;
            case KeyEvent.KEYCODE_EQUALS: return GHOSTTY_KEY_EQUAL;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return GHOSTTY_KEY_BRACKET_LEFT;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return GHOSTTY_KEY_BRACKET_RIGHT;
            case KeyEvent.KEYCODE_BACKSLASH: return GHOSTTY_KEY_BACKSLASH;
            case KeyEvent.KEYCODE_SEMICOLON: return GHOSTTY_KEY_SEMICOLON;
            case KeyEvent.KEYCODE_APOSTROPHE: return GHOSTTY_KEY_QUOTE;
            case KeyEvent.KEYCODE_COMMA: return GHOSTTY_KEY_COMMA;
            case KeyEvent.KEYCODE_PERIOD: return GHOSTTY_KEY_PERIOD;
            case KeyEvent.KEYCODE_SLASH: return GHOSTTY_KEY_SLASH;
            case KeyEvent.KEYCODE_ALT_LEFT: return GHOSTTY_KEY_ALT_LEFT;
            case KeyEvent.KEYCODE_ALT_RIGHT: return GHOSTTY_KEY_ALT_RIGHT;
            case KeyEvent.KEYCODE_CTRL_LEFT: return GHOSTTY_KEY_CONTROL_LEFT;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return GHOSTTY_KEY_CONTROL_RIGHT;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return GHOSTTY_KEY_SHIFT_LEFT;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return GHOSTTY_KEY_SHIFT_RIGHT;
            case KeyEvent.KEYCODE_META_LEFT: return GHOSTTY_KEY_META_LEFT;
            case KeyEvent.KEYCODE_META_RIGHT: return GHOSTTY_KEY_META_RIGHT;
            case KeyEvent.KEYCODE_CAPS_LOCK: return GHOSTTY_KEY_CAPS_LOCK;
            case KeyEvent.KEYCODE_NUM_LOCK: return GHOSTTY_KEY_NUM_LOCK;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return GHOSTTY_KEY_NUMPAD_ADD;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return GHOSTTY_KEY_NUMPAD_SUBTRACT;
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return GHOSTTY_KEY_NUMPAD_MULTIPLY;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return GHOSTTY_KEY_NUMPAD_DIVIDE;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return GHOSTTY_KEY_NUMPAD_DECIMAL;
            case KeyEvent.KEYCODE_NUMPAD_COMMA: return GHOSTTY_KEY_NUMPAD_COMMA;
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return GHOSTTY_KEY_NUMPAD_ENTER;
            case KeyEvent.KEYCODE_NUMPAD_EQUALS: return GHOSTTY_KEY_NUMPAD_EQUAL;
            default: return GHOSTTY_KEY_UNIDENTIFIED;
        }
    }

    public static int buildMods(boolean shift, boolean ctrl, boolean alt, boolean superKey,
                                boolean capsLock, boolean numLock) {
        int mods = 0;
        if (shift) mods |= GhosttyNative.MOD_SHIFT;
        if (ctrl) mods |= GhosttyNative.MOD_CTRL;
        if (alt) mods |= GhosttyNative.MOD_ALT;
        if (superKey) mods |= GhosttyNative.MOD_SUPER;
        if (capsLock) mods |= GhosttyNative.MOD_CAPS_LOCK;
        if (numLock) mods |= GhosttyNative.MOD_NUM_LOCK;
        return mods;
    }

    /**
     * Encodes an Android key event using {@link GhosttyTerminalBackend#encodeKey}.
     *
     * @return encoded bytes, or {@code null} if nothing was produced or the key is unhandled.
     */
    public static byte[] encodeAndroidKey(
        GhosttyTerminalBackend backend,
        int action,
        int androidKeyCode,
        int mods,
        int unshiftedCodepoint,
        String utf8) {
        if (backend == null || !backend.isValid()) return null;
        int ghosttyKey = mapAndroidKeyCode(androidKeyCode);
        if (ghosttyKey == GHOSTTY_KEY_UNIDENTIFIED && (utf8 == null || utf8.isEmpty())) {
            return null;
        }
        byte[] out = new byte[64];
        int written = backend.encodeKey(
            action, ghosttyKey, mods, 0, false, utf8, unshiftedCodepoint, out);
        if (written <= 0) return null;
        byte[] result = new byte[written];
        System.arraycopy(out, 0, result, 0, written);
        return result;
    }
}
