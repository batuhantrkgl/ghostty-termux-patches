package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/**
 * Managed wrapper around {@link GhosttyNative} for a single terminal session.
 * <p>
 * Safe to reference on JVM unit tests where {@code libtermux-ghostty.so} is not present:
 * {@link #isAvailable()} returns {@code false} and {@link #createIfAvailable} returns {@code null}.
 */
public final class GhosttyTerminalBackend implements GhosttyNative.Callback {

    public interface Listener {
        void onWritePty(byte[] data);
        void onTitleChanged(String title);
        void onBell();
        void onClipboardWrite(int location, String mime, byte[] data);
        void onPwdChanged(String pwd);
    }

    private static volatile Boolean sAvailable;

    public static boolean isAvailable() {
        Boolean cached = sAvailable;
        if (cached != null) return cached;
        synchronized (GhosttyTerminalBackend.class) {
            if (sAvailable == null) {
                try {
                    // Triggers GhosttyNative static initializer (System.loadLibrary("termux-ghostty")).
                    GhosttyNative.nativeIsAtBottom(0L);
                    sAvailable = Boolean.TRUE;
                } catch (UnsatisfiedLinkError | NoClassDefFoundError e) {
                    sAvailable = Boolean.FALSE;
                }
            }
            return sAvailable;
        }
    }

    public static GhosttyTerminalBackend createIfAvailable(
        int cols, int rows, int cellWidthPx, int cellHeightPx, Listener listener) {
        if (!isAvailable()) return null;
        long handle = GhosttyNative.nativeCreate(cols, rows, cellWidthPx, cellHeightPx, null);
        // Re-create with callback wired directly to the backend instance.
        if (handle != 0L) {
            GhosttyNative.nativeDestroy(handle);
        }
        return new GhosttyTerminalBackend(cols, rows, cellWidthPx, cellHeightPx, listener);
    }

    private long mHandle;
    private final Listener mListener;
    private volatile String mTitle;
    private volatile String mPwd;

    // Raw snapshot of the latest visible grid (zero-alloc copy per frame; decoded lazily).
    private int mCols;
    private int mRows;
    private int[] mSnapshotCells;
    private byte[] mSnapshotUtf8;
    private int mSnapshotUtf8Len = 0;

    private GhosttyTerminalBackend(
        int cols, int rows, int cellWidthPx, int cellHeightPx, Listener listener) {
        mListener = listener;
        mCols = Math.max(1, cols);
        mRows = Math.max(1, rows);
        mHandle = GhosttyNative.nativeCreate(mCols, mRows, cellWidthPx, cellHeightPx, this);
        if (mHandle != 0L) {
            // Enable Kitty graphics with a 64 MiB storage limit.
            GhosttyNative.nativeConfigureKittyGraphics(mHandle, 64L * 1024L * 1024L, false, null);
        }
    }

    public synchronized boolean isValid() {
        return mHandle != 0L;
    }

    public synchronized void destroy() {
        if (mHandle != 0L) {
            GhosttyNative.nativeDestroy(mHandle);
            mHandle = 0L;
        }
    }

    public synchronized void reset() {
        if (mHandle != 0L) {
            GhosttyNative.nativeReset(mHandle);
        }
    }

    public synchronized void vtWrite(byte[] data, int offset, int length) {
        if (mHandle != 0L && data != null && length > 0) {
            GhosttyNative.nativeVtWrite(mHandle, data, offset, length);
        }
    }

    public synchronized void resize(int cols, int rows, int cellWidthPx, int cellHeightPx) {
        mCols = Math.max(1, cols);
        mRows = Math.max(1, rows);
        if (mHandle != 0L) {
            GhosttyNative.nativeResize(mHandle, mCols, mRows, cellWidthPx, cellHeightPx);
        }
    }

    public synchronized void scrollViewport(int deltaRows) {
        if (mHandle != 0L) {
            GhosttyNative.nativeScrollViewport(mHandle, deltaRows);
        }
    }

    public synchronized void scrollToBottom() {
        if (mHandle != 0L) {
            GhosttyNative.nativeScrollToBottom(mHandle);
        }
    }

    public synchronized boolean isAtBottom() {
        return mHandle == 0L || GhosttyNative.nativeIsAtBottom(mHandle);
    }

    public synchronized void getScrollbar(long[] outScrollbar) {
        if (mHandle != 0L && outScrollbar != null && outScrollbar.length >= 3) {
            GhosttyNative.nativeGetScrollbar(mHandle, outScrollbar);
        }
    }

    public synchronized void configureKittyGraphics(long storageLimitBytes, boolean allowFile, String tempDir) {
        if (mHandle != 0L) {
            GhosttyNative.nativeConfigureKittyGraphics(mHandle, storageLimitBytes, allowFile, tempDir);
        }
    }

    public synchronized int encodeKey(
        int action, int keyCode, int mods, int consumedMods,
        boolean composing, String utf8, int unshiftedCodepoint, byte[] outBuf) {
        if (mHandle == 0L) return -1;
        return GhosttyNative.nativeEncodeKey(
            mHandle, action, keyCode, mods, consumedMods, composing, utf8, unshiftedCodepoint, outBuf);
    }

    public synchronized int getKittyKeyboardFlags() {
        return mHandle != 0L ? GhosttyNative.nativeGetKittyKeyboardFlags(mHandle) : 0;
    }

    public synchronized int getCursorStyle() {
        return mHandle != 0L ? GhosttyNative.nativeGetCursorStyle(mHandle) : GhosttyNative.CURSOR_STYLE_BLOCK;
    }

    public synchronized boolean isCursorVisible() {
        return mHandle == 0L || GhosttyNative.nativeIsCursorVisible(mHandle);
    }

    public synchronized boolean isAlternateScreen() {
        return mHandle != 0L && GhosttyNative.nativeIsAlternateScreen(mHandle);
    }

    public synchronized int getMouseMode() {
        return mHandle != 0L ? GhosttyNative.nativeGetMouseMode(mHandle) : GhosttyNative.MOUSE_MODE_NONE;
    }

    public synchronized boolean isMouseTrackingActive() {
        return getMouseMode() != GhosttyNative.MOUSE_MODE_NONE;
    }

    public synchronized boolean renderUpdate(
        int[] outMeta, int[] outCells, byte[] outUtf8, int[] outImagesMeta, byte[] outImagePixels) {
        if (mHandle == 0L) return false;
        boolean updated = GhosttyNative.nativeRenderUpdate(
            mHandle, outMeta, outCells, outUtf8, outImagesMeta, outImagePixels);
        if (updated && outMeta != null && outCells != null) {
            captureGridText(outMeta, outCells, outUtf8);
        }
        return updated;
    }

    private void captureGridText(int[] meta, int[] cells, byte[] utf8) {
        int cols = meta[GhosttyNative.META_COLS];
        int rows = meta[GhosttyNative.META_ROWS];
        int needed = cols * rows * GhosttyNative.CELL_STRIDE;
        if (cols <= 0 || rows <= 0 || cells.length < needed) return;

        mCols = cols;
        mRows = rows;
        if (mSnapshotCells == null || mSnapshotCells.length < needed) {
            mSnapshotCells = new int[needed];
        }
        System.arraycopy(cells, 0, mSnapshotCells, 0, needed);

        int utf8Used = Math.max(0, meta[GhosttyNative.META_UTF8_BYTES_USED]);
        if (utf8 != null && utf8Used > 0 && utf8Used <= utf8.length) {
            if (mSnapshotUtf8 == null || mSnapshotUtf8.length < utf8Used) {
                mSnapshotUtf8 = new byte[Math.max(utf8Used, 4096)];
            }
            System.arraycopy(utf8, 0, mSnapshotUtf8, 0, utf8Used);
            mSnapshotUtf8Len = utf8Used;
        } else {
            mSnapshotUtf8Len = 0;
        }
    }

    private String decodeSnapshotCell(int col, int row) {
        if (mSnapshotCells == null || row < 0 || row >= mRows || col < 0 || col >= mCols) return "";
        int base = (row * mCols + col) * GhosttyNative.CELL_STRIDE;
        int flags = mSnapshotCells[base + GhosttyNative.CELL_FLAGS];
        int wide = (flags & GhosttyNative.CELL_WIDE_MASK) >>> GhosttyNative.CELL_WIDE_SHIFT;
        if (wide == GhosttyNative.CELL_WIDE_SPACER_TAIL || wide == GhosttyNative.CELL_WIDE_SPACER_HEAD) {
            return "";
        }
        int utf8Info = mSnapshotCells[base + GhosttyNative.CELL_UTF8_INFO];
        int utf8Len = (utf8Info >>> 24) & 0xFF;
        int utf8Off = utf8Info & 0x00FFFFFF;
        if (utf8Len > 0 && mSnapshotUtf8 != null && utf8Off + utf8Len <= mSnapshotUtf8Len) {
            return new String(mSnapshotUtf8, utf8Off, utf8Len, StandardCharsets.UTF_8);
        }
        int cp = mSnapshotCells[base + GhosttyNative.CELL_CODEPOINT];
        if (cp > 0 && Character.isValidCodePoint(cp)) {
            return new String(Character.toChars(cp));
        }
        return " ";
    }

    public synchronized String getSelectedText(int x1, int y1, int x2, int y2) {
        if (mSnapshotCells == null || mCols <= 0 || mRows <= 0) return "";
        int r1 = Math.max(0, Math.min(y1, mRows - 1));
        int r2 = Math.max(0, Math.min(y2, mRows - 1));
        if (r1 > r2) {
            int tmp = r1; r1 = r2; r2 = tmp;
            tmp = x1; x1 = x2; x2 = tmp;
        } else if (r1 == r2 && x1 > x2) {
            int tmp = x1; x1 = x2; x2 = tmp;
        }
        StringBuilder sb = new StringBuilder();
        for (int r = r1; r <= r2; r++) {
            int cStart = (r == r1) ? Math.max(0, x1) : 0;
            int cEnd = (r == r2) ? Math.min(mCols - 1, x2) : (mCols - 1);
            StringBuilder line = new StringBuilder();
            for (int c = cStart; c <= cEnd; c++) {
                line.append(decodeSnapshotCell(c, r));
            }
            // Trim trailing spaces on each line.
            int len = line.length();
            while (len > 0 && line.charAt(len - 1) == ' ') len--;
            sb.append(line, 0, len);
            if (r < r2) sb.append('\n');
        }
        return sb.toString();
    }

    public synchronized String getWordAtLocation(int col, int row) {
        if (mSnapshotCells == null || row < 0 || row >= mRows || col < 0 || col >= mCols) return "";
        int c1 = col;
        int c2 = col;
        while (c1 > 0 && !isWhitespaceCell(decodeSnapshotCell(c1 - 1, row))) c1--;
        while (c2 < mCols - 1 && !isWhitespaceCell(decodeSnapshotCell(c2 + 1, row))) c2++;
        StringBuilder sb = new StringBuilder();
        for (int c = c1; c <= c2; c++) {
            String cell = decodeSnapshotCell(c, row);
            if (!isWhitespaceCell(cell)) sb.append(cell);
        }
        return sb.toString();
    }

    public synchronized String getUrlAtLocation(int col, int row) {
        if (mSnapshotCells == null || row < 0 || row >= mRows || col < 0 || col >= mCols) return null;
        StringBuilder line = new StringBuilder(mCols);
        for (int c = 0; c < mCols; c++) {
            line.append(decodeSnapshotCell(c, row));
        }
        return extractUrlAtColumn(line.toString(), col);
    }

    /**
     * Extracts an {@code http://} or {@code https://} URL spanning {@code col} in {@code line},
     * trimming enclosing brackets/quotes and trailing punctuation.
     */
    public static String extractUrlAtColumn(String line, int col) {
        if (line == null || col < 0 || col >= line.length()) return null;
        if (Character.isWhitespace(line.charAt(col))) return null;

        int start = col;
        int end = col;
        while (start > 0 && !Character.isWhitespace(line.charAt(start - 1))) start--;
        while (end < line.length() - 1 && !Character.isWhitespace(line.charAt(end + 1))) end++;

        String token = line.substring(start, end + 1);
        int schemeIdx = token.indexOf("https://");
        if (schemeIdx < 0) {
            schemeIdx = token.indexOf("http://");
        }
        if (schemeIdx < 0) return null;

        int urlStart = start + schemeIdx;
        int urlEnd = end;
        while (urlEnd > urlStart && isTrailingUrlPunctuation(line.charAt(urlEnd))) {
            urlEnd--;
        }
        if (col < urlStart || col > urlEnd) return null;

        String url = line.substring(urlStart, urlEnd + 1);
        if ("http://".equals(url) || "https://".equals(url)) return null;
        return url;
    }

    private static boolean isTrailingUrlPunctuation(char ch) {
        return ch == '.' || ch == ',' || ch == ';' || ch == ':' || ch == '!'
            || ch == '?' || ch == ')' || ch == ']' || ch == '>' || ch == '"' || ch == '\'';
    }

    public static final class SearchMatch {
        public final int row;
        public final int col;
        public final int length;
        public final String line;

        public SearchMatch(int row, int col, int length, String line) {
            this.row = row;
            this.col = col;
            this.length = length;
            this.line = line;
        }
    }

    public synchronized String getVisibleText() {
        if (mSnapshotCells == null || mCols <= 0 || mRows <= 0) return "";
        return getSelectedText(0, 0, mCols - 1, mRows - 1);
    }

    public synchronized java.util.List<SearchMatch> findInVisibleGrid(String query) {
        return findMatches(getVisibleText(), query);
    }

    public static java.util.List<SearchMatch> findMatches(String text, String query) {
        java.util.List<SearchMatch> matches = new java.util.ArrayList<>();
        if (text == null || text.isEmpty() || query == null || query.isEmpty()) return matches;

        String lowerQuery = query.toLowerCase(java.util.Locale.ROOT);
        int qLen = lowerQuery.length();
        String[] lines = text.split("\n", -1);
        for (int row = 0; row < lines.length; row++) {
            String line = lines[row];
            String lowerLine = line.toLowerCase(java.util.Locale.ROOT);
            int idx = 0;
            while (idx <= lowerLine.length() - qLen) {
                int found = lowerLine.indexOf(lowerQuery, idx);
                if (found < 0) break;
                matches.add(new SearchMatch(row, found, qLen, line));
                idx = found + Math.max(1, qLen);
            }
        }
        return matches;
    }

    private static boolean isWhitespaceCell(String s) {
        return s == null || s.isEmpty() || " ".equals(s);
    }

    public int getCols() {
        return mCols;
    }

    public int getRows() {
        return mRows;
    }

    public String getTitle() {
        return mTitle;
    }

    public String getPwd() {
        return mPwd;
    }

    // --- GhosttyNative.Callback ---

    @Override
    public void onWritePty(byte[] data) {
        if (mListener != null) mListener.onWritePty(data);
    }

    @Override
    public void onTitleChanged(String title) {
        mTitle = title;
        if (mListener != null) mListener.onTitleChanged(title);
    }

    @Override
    public void onBell() {
        if (mListener != null) mListener.onBell();
    }

    @Override
    public void onClipboardWrite(int location, String mime, byte[] data) {
        if (mListener != null) mListener.onClipboardWrite(location, mime, data);
    }

    @Override
    public void onPwdChanged(String pwd) {
        mPwd = pwd;
        if (mListener != null) mListener.onPwdChanged(pwd);
    }
}
