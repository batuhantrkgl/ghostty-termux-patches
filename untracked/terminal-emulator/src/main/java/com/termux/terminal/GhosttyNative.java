package com.termux.terminal;

/**
 * JNI bridge to libghostty-vt (compiled into libtermux-ghostty.so).
 */
public final class GhosttyNative {

    static {
        System.loadLibrary("termux-ghostty");
    }

    private GhosttyNative() {}

    /**
     * Callbacks invoked synchronously from native code during {@link #nativeVtWrite}.
     */
    public interface Callback {
        void onWritePty(byte[] data);
        void onTitleChanged(String title);
        void onBell();
        void onClipboardWrite(int location, String mime, byte[] data);
        void onPwdChanged(String pwd);
    }

    // --- outMeta indices for nativeRenderUpdate ---
    public static final int META_COLS = 0;
    public static final int META_ROWS = 1;
    public static final int META_DIRTY = 2;
    public static final int META_CURSOR_VISIBLE = 3;
    public static final int META_CURSOR_X = 4;
    public static final int META_CURSOR_Y = 5;
    public static final int META_CURSOR_STYLE = 6;
    public static final int META_CURSOR_BLINKING = 7;
    public static final int META_CURSOR_WIDE_TAIL = 8;
    public static final int META_DEFAULT_FG = 9;
    public static final int META_DEFAULT_BG = 10;
    public static final int META_CURSOR_COLOR = 11;
    public static final int META_UTF8_BYTES_USED = 12;
    public static final int META_IMAGE_COUNT = 13;
    public static final int META_IMAGE_PIXELS_USED = 14;
    public static final int META_RESERVED = 15;
    public static final int META_PALETTE_OFFSET = 16;
    public static final int META_MIN_SIZE = 16 + 256;

    // --- Dirty state values (META_DIRTY) ---
    public static final int DIRTY_FALSE = 0;
    public static final int DIRTY_PARTIAL = 1;
    public static final int DIRTY_FULL = 2;

    // --- Cursor visual style values (META_CURSOR_STYLE / nativeGetCursorStyle) ---
    public static final int CURSOR_STYLE_BAR = 0;
    public static final int CURSOR_STYLE_BLOCK = 1;
    public static final int CURSOR_STYLE_UNDERLINE = 2;
    public static final int CURSOR_STYLE_BLOCK_HOLLOW = 3;

    // --- Cell stride & field offsets in outCells ---
    public static final int CELL_STRIDE = 5;
    public static final int CELL_CODEPOINT = 0;
    public static final int CELL_FG = 1;
    public static final int CELL_BG = 2;
    public static final int CELL_FLAGS = 3;
    public static final int CELL_UTF8_INFO = 4;

    // --- Style & cell flags packed into CELL_FLAGS ---
    public static final int STYLE_FLAG_BOLD = 1 << 0;
    public static final int STYLE_FLAG_ITALIC = 1 << 1;
    public static final int STYLE_FLAG_FAINT = 1 << 2;
    public static final int STYLE_FLAG_BLINK = 1 << 3;
    public static final int STYLE_FLAG_INVERSE = 1 << 4;
    public static final int STYLE_FLAG_INVISIBLE = 1 << 5;
    public static final int STYLE_FLAG_STRIKETHROUGH = 1 << 6;
    public static final int STYLE_FLAG_OVERLINE = 1 << 7;
    public static final int STYLE_UNDERLINE_SHIFT = 8;
    public static final int STYLE_UNDERLINE_MASK = 0x7 << STYLE_UNDERLINE_SHIFT;
    public static final int CELL_WIDE_SHIFT = 16;
    public static final int CELL_WIDE_MASK = 0x3 << CELL_WIDE_SHIFT;
    public static final int CELL_FLAG_SELECTED = 1 << 18;

    // --- Cell wide values ((flags & CELL_WIDE_MASK) >>> CELL_WIDE_SHIFT) ---
    public static final int CELL_WIDE_NARROW = 0;
    public static final int CELL_WIDE_WIDE = 1;
    public static final int CELL_WIDE_SPACER_TAIL = 2;
    public static final int CELL_WIDE_SPACER_HEAD = 3;

    // --- Image placement stride & field offsets in outImagesMeta ---
    public static final int IMAGE_META_STRIDE = 14;
    public static final int IMG_ID = 0;
    public static final int IMG_COL = 1;
    public static final int IMG_ROW = 2;
    public static final int IMG_WIDTH_PX = 3;
    public static final int IMG_HEIGHT_PX = 4;
    public static final int IMG_SRC_X = 5;
    public static final int IMG_SRC_Y = 6;
    public static final int IMG_SRC_WIDTH = 7;
    public static final int IMG_SRC_HEIGHT = 8;
    public static final int IMG_FULL_WIDTH = 9;
    public static final int IMG_FULL_HEIGHT = 10;
    public static final int IMG_PIXEL_OFFSET = 11;
    public static final int IMG_PIXEL_LEN = 12;
    public static final int IMG_LAYER = 13;

    // --- Key action values for nativeEncodeKey ---
    public static final int KEY_ACTION_RELEASE = 0;
    public static final int KEY_ACTION_PRESS = 1;
    public static final int KEY_ACTION_REPEAT = 2;

    // --- Modifier bitmask for nativeEncodeKey ---
    public static final int MOD_SHIFT = 1 << 0;
    public static final int MOD_CTRL = 1 << 1;
    public static final int MOD_ALT = 1 << 2;
    public static final int MOD_SUPER = 1 << 3;
    public static final int MOD_CAPS_LOCK = 1 << 4;
    public static final int MOD_NUM_LOCK = 1 << 5;

    // --- Mouse mode bitmask returned by nativeGetMouseMode ---
    public static final int MOUSE_MODE_NONE = 0;
    public static final int MOUSE_MODE_X10 = 1 << 0;
    public static final int MOUSE_MODE_NORMAL = 1 << 1;
    public static final int MOUSE_MODE_BUTTON = 1 << 2;
    public static final int MOUSE_MODE_ANY = 1 << 3;
    public static final int MOUSE_FORMAT_SGR = 1 << 4;
    public static final int MOUSE_FORMAT_UTF8 = 1 << 5;
    public static final int MOUSE_FORMAT_URXVT = 1 << 6;
    public static final int MOUSE_FORMAT_SGR_PIXELS = 1 << 7;

    // --- Clipboard location values for Callback.onClipboardWrite ---
    public static final int CLIPBOARD_STANDARD = 0;
    public static final int CLIPBOARD_SELECTION = 1;
    public static final int CLIPBOARD_PRIMARY = 2;

    public static native long nativeCreate(
        int cols, int rows, int cellWidthPx, int cellHeightPx, Callback callback);

    public static native void nativeDestroy(long handle);

    public static native void nativeReset(long handle);

    public static native void nativeVtWrite(long handle, byte[] data, int offset, int length);

    public static native void nativeResize(
        long handle, int cols, int rows, int cellWidthPx, int cellHeightPx);

    public static native void nativeScrollViewport(long handle, int deltaRows);

    public static native void nativeScrollToBottom(long handle);

    public static native boolean nativeIsAtBottom(long handle);

    public static native void nativeGetScrollbar(long handle, long[] outScrollbar);

    public static native void nativeConfigureKittyGraphics(
        long handle, long storageLimitBytes, boolean allowFile, String tempDir);

    public static native int nativeEncodeKey(
        long handle,
        int action,
        int keyCode,
        int mods,
        int consumedMods,
        boolean composing,
        String utf8,
        int unshiftedCodepoint,
        byte[] outBuf);

    public static native int nativeGetKittyKeyboardFlags(long handle);

    public static native int nativeGetCursorStyle(long handle);

    public static native boolean nativeIsCursorVisible(long handle);

    public static native boolean nativeIsAlternateScreen(long handle);

    public static native int nativeGetMouseMode(long handle);

    public static native boolean nativeRenderUpdate(
        long handle,
        int[] outMeta,
        int[] outCells,
        byte[] outUtf8,
        int[] outImagesMeta,
        byte[] outImagePixels);
}
