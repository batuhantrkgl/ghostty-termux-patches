package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.SparseArray;

import com.termux.terminal.GhosttyNative;
import com.termux.terminal.GhosttyTerminalBackend;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Canvas-based {@link ITerminalRenderer} backed by {@link GhosttyNative#nativeRenderUpdate}.
 * <p>
 * Supports Ghostty themes, opacity, window padding, full RGB/palette colors, text attributes
 * (bold, italic, faint, inverse, invisible, underline, strikethrough, overline), wide/grapheme
 * cells, cursor styles, selection highlight, and Kitty graphics RGBA8888 image placements.
 */
public final class GhosttyCanvasRenderer implements ITerminalRenderer {

    private final int mTextSize;
    private final Typeface mNormalTypeface;
    private final Typeface mBoldTypeface;
    private final Typeface mItalicTypeface;
    private final Typeface mBoldItalicTypeface;

    private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBgPaint = new Paint();
    private final Paint mImagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final float mFontWidth;
    private final int mFontLineSpacing;
    private final int mFontAscent;
    private final int mFontLineSpacingAndAscent;

    private int mPaddingX = 0;
    private int mPaddingY = 0;
    private float mBackgroundOpacity = 1.0f;

    private Integer mThemeBackground;
    private Integer mThemeForeground;
    private Integer mThemeCursorColor;
    private Integer mThemeSelectionBg;
    private Integer mThemeSelectionFg;

    private Integer mCursorStyleOverride;
    private Boolean mCursorBlinkOverride;

    private final int[] mMeta = new int[GhosttyNative.META_MIN_SIZE];
    private int[] mCells = new int[80 * 24 * GhosttyNative.CELL_STRIDE];
    private final byte[] mUtf8 = new byte[64 * 1024];
    private final int[] mImagesMeta = new int[64 * GhosttyNative.IMAGE_META_STRIDE];
    private byte[] mImagePixels = new byte[4 * 1024 * 1024];

    private final SparseArray<Bitmap> mBitmapCache = new SparseArray<>();
    private final Rect mSrcRect = new Rect();
    private final RectF mDstRect = new RectF();

    public GhosttyCanvasRenderer(int textSize, Typeface typeface) {
        mTextSize = textSize;
        mNormalTypeface = typeface != null ? typeface : Typeface.MONOSPACE;
        mBoldTypeface = Typeface.create(mNormalTypeface, Typeface.BOLD);
        mItalicTypeface = Typeface.create(mNormalTypeface, Typeface.ITALIC);
        mBoldItalicTypeface = Typeface.create(mNormalTypeface, Typeface.BOLD_ITALIC);

        mTextPaint.setTypeface(mNormalTypeface);
        mTextPaint.setTextSize(textSize);

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");
    }

    @Override
    public float getFontWidth() {
        return mFontWidth;
    }

    @Override
    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }

    @Override
    public void setPadding(int paddingX, int paddingY) {
        mPaddingX = Math.max(0, paddingX);
        mPaddingY = Math.max(0, paddingY);
    }

    @Override
    public void setBackgroundOpacity(float opacity) {
        mBackgroundOpacity = Math.max(0.0f, Math.min(1.0f, opacity));
    }

    @Override
    public void setThemeColors(
        Integer background,
        Integer foreground,
        Integer cursorColor,
        Integer selectionBackground,
        Integer selectionForeground,
        int[] paletteOverrides) {
        mThemeBackground = background;
        mThemeForeground = foreground;
        mThemeCursorColor = cursorColor;
        mThemeSelectionBg = selectionBackground;
        mThemeSelectionFg = selectionForeground;
    }

    @Override
    public void setCursorStyleOverride(Integer cursorStyle, Boolean cursorBlink) {
        mCursorStyleOverride = cursorStyle;
        mCursorBlinkOverride = cursorBlink;
    }

    @Override
    public void render(
        TerminalSession session,
        TerminalEmulator emulator,
        Canvas canvas,
        int topRow,
        int selectionY1,
        int selectionY2,
        int selectionX1,
        int selectionX2,
        boolean cursorBlinkState) {

        GhosttyTerminalBackend backend = (session != null) ? session.getGhosttyBackend() : null;
        if (backend == null || !backend.isValid()) {
            return;
        }

        int estCols = Math.max(1, backend.getCols());
        int estRows = Math.max(1, backend.getRows());
        int neededCells = estCols * estRows * GhosttyNative.CELL_STRIDE;
        if (mCells.length < neededCells) {
            mCells = new int[neededCells];
        }

        if (!backend.renderUpdate(mMeta, mCells, mUtf8, mImagesMeta, mImagePixels)) {
            return;
        }

        int cols = mMeta[GhosttyNative.META_COLS];
        int rows = mMeta[GhosttyNative.META_ROWS];
        if (cols <= 0 || rows <= 0) return;

        if (mCells.length < cols * rows * GhosttyNative.CELL_STRIDE) {
            mCells = new int[cols * rows * GhosttyNative.CELL_STRIDE];
            backend.renderUpdate(mMeta, mCells, mUtf8, mImagesMeta, mImagePixels);
        }

        int nativeDefaultBg = mMeta[GhosttyNative.META_DEFAULT_BG];
        int nativeDefaultFg = mMeta[GhosttyNative.META_DEFAULT_FG];
        int defaultBg = mThemeBackground != null ? mThemeBackground
            : (nativeDefaultBg != 0 && nativeDefaultBg != 0xFF000000 ? nativeDefaultBg : 0xFF282C34);
        int defaultFg = mThemeForeground != null ? mThemeForeground
            : (nativeDefaultFg != 0 ? nativeDefaultFg : 0xFFFFFFFF);

        int bgWithAlpha = applyOpacity(defaultBg, mBackgroundOpacity);
        canvas.drawColor(bgWithAlpha, PorterDuff.Mode.SRC);

        int selBg = mThemeSelectionBg != null ? mThemeSelectionBg : 0xFF44475A;
        int selFg = mThemeSelectionFg != null ? mThemeSelectionFg : defaultFg;

        for (int row = 0; row < rows; row++) {
            float rowTop = mPaddingY + row * mFontLineSpacing;
            float rowBottom = rowTop + mFontLineSpacing;
            float baseline = rowBottom - mFontLineSpacingAndAscent;

            int selx1 = -1;
            int selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                selx1 = (row == selectionY1) ? selectionX1 : 0;
                selx2 = (row == selectionY2) ? selectionX2 : cols - 1;
            }

            for (int col = 0; col < cols; col++) {
                int base = (row * cols + col) * GhosttyNative.CELL_STRIDE;
                int codepoint = mCells[base + GhosttyNative.CELL_CODEPOINT];
                int fg = mCells[base + GhosttyNative.CELL_FG];
                int bg = mCells[base + GhosttyNative.CELL_BG];
                int flags = mCells[base + GhosttyNative.CELL_FLAGS];
                int utf8Info = mCells[base + GhosttyNative.CELL_UTF8_INFO];

                if (mThemeForeground != null && fg == nativeDefaultFg) fg = defaultFg;
                if (mThemeBackground != null && bg == nativeDefaultBg) bg = defaultBg;

                int wide = (flags & GhosttyNative.CELL_WIDE_MASK) >>> GhosttyNative.CELL_WIDE_SHIFT;
                if (wide == GhosttyNative.CELL_WIDE_SPACER_TAIL || wide == GhosttyNative.CELL_WIDE_SPACER_HEAD) {
                    continue;
                }

                boolean isSelected = (col >= selx1 && col <= selx2)
                    || ((flags & GhosttyNative.CELL_FLAG_SELECTED) != 0);
                boolean inverse = (flags & GhosttyNative.STYLE_FLAG_INVERSE) != 0;

                if (inverse) {
                    int tmp = fg;
                    fg = bg;
                    bg = tmp;
                }
                if (isSelected) {
                    bg = selBg;
                    fg = selFg;
                }

                float cellLeft = mPaddingX + col * mFontWidth;
                float cellWidth = (wide == GhosttyNative.CELL_WIDE_WIDE) ? (mFontWidth * 2f) : mFontWidth;
                float cellRight = cellLeft + cellWidth;

                if (bg != defaultBg || isSelected || inverse) {
                    mBgPaint.setColor(applyOpacity(bg, mBackgroundOpacity));
                    canvas.drawRect(cellLeft, rowTop, cellRight, rowBottom, mBgPaint);
                }

                if ((flags & GhosttyNative.STYLE_FLAG_INVISIBLE) != 0) {
                    continue;
                }

                String glyph = extractCellText(codepoint, utf8Info);
                if (glyph != null && !glyph.equals(" ")) {
                    boolean bold = (flags & GhosttyNative.STYLE_FLAG_BOLD) != 0;
                    boolean italic = (flags & GhosttyNative.STYLE_FLAG_ITALIC) != 0;
                    boolean faint = (flags & GhosttyNative.STYLE_FLAG_FAINT) != 0;

                    if (bold && italic) mTextPaint.setTypeface(mBoldItalicTypeface);
                    else if (bold) mTextPaint.setTypeface(mBoldTypeface);
                    else if (italic) mTextPaint.setTypeface(mItalicTypeface);
                    else mTextPaint.setTypeface(mNormalTypeface);

                    int textColor = faint ? applyOpacity(fg, 0.65f) : fg;
                    mTextPaint.setColor(textColor);
                    canvas.drawText(glyph, cellLeft, baseline, mTextPaint);
                }

                boolean underline = (flags & GhosttyNative.STYLE_UNDERLINE_MASK) != 0;
                if (underline) {
                    mBgPaint.setColor(fg);
                    float y = baseline + Math.max(1f, mTextSize * 0.08f);
                    canvas.drawRect(cellLeft, y, cellRight, y + Math.max(1f, mTextSize * 0.06f), mBgPaint);
                }
                if ((flags & GhosttyNative.STYLE_FLAG_STRIKETHROUGH) != 0) {
                    mBgPaint.setColor(fg);
                    float y = rowTop + mFontLineSpacing * 0.5f;
                    canvas.drawRect(cellLeft, y, cellRight, y + Math.max(1f, mTextSize * 0.06f), mBgPaint);
                }
                if ((flags & GhosttyNative.STYLE_FLAG_OVERLINE) != 0) {
                    mBgPaint.setColor(fg);
                    canvas.drawRect(cellLeft, rowTop, cellRight, rowTop + Math.max(1f, mTextSize * 0.06f), mBgPaint);
                }
            }
        }

        // Draw Kitty graphics placements.
        drawKittyImages(canvas);

        // Draw cursor.
        boolean cursorVisible = mMeta[GhosttyNative.META_CURSOR_VISIBLE] != 0;
        boolean shouldBlink = mCursorBlinkOverride != null
            ? mCursorBlinkOverride
            : (mMeta[GhosttyNative.META_CURSOR_BLINKING] != 0);
        if (cursorVisible && (!shouldBlink || cursorBlinkState)) {
            int cx = mMeta[GhosttyNative.META_CURSOR_X];
            int cy = mMeta[GhosttyNative.META_CURSOR_Y];
            if (cx >= 0 && cx < cols && cy >= 0 && cy < rows) {
                int style = mCursorStyleOverride != null
                    ? mCursorStyleOverride
                    : mMeta[GhosttyNative.META_CURSOR_STYLE];
                int cursorColor = mThemeCursorColor != null
                    ? mThemeCursorColor
                    : mMeta[GhosttyNative.META_CURSOR_COLOR];
                if (cursorColor == 0 || cursorColor == defaultBg) cursorColor = defaultFg;
                if (cursorColor == 0 || cursorColor == defaultBg) cursorColor = 0xFFFFFFFF;

                float left = mPaddingX + cx * mFontWidth;
                float top = mPaddingY + cy * mFontLineSpacing;
                float right = left + mFontWidth;
                float bottom = top + mFontLineSpacing;

                mBgPaint.setColor(cursorColor);
                if (style == GhosttyNative.CURSOR_STYLE_BAR) {
                    float barW = Math.max(2f, mFontWidth * 0.14f);
                    canvas.drawRect(left, top, left + barW, bottom, mBgPaint);
                } else if (style == GhosttyNative.CURSOR_STYLE_UNDERLINE) {
                    float ulH = Math.max(2f, mFontLineSpacing * 0.12f);
                    canvas.drawRect(left, bottom - ulH, right, bottom, mBgPaint);
                } else if (style == GhosttyNative.CURSOR_STYLE_BLOCK_HOLLOW) {
                    mBgPaint.setStyle(Paint.Style.STROKE);
                    mBgPaint.setStrokeWidth(Math.max(1.5f, mFontWidth * 0.1f));
                    canvas.drawRect(left, top, right, bottom, mBgPaint);
                    mBgPaint.setStyle(Paint.Style.FILL);
                } else {
                    mBgPaint.setColor(applyOpacity(cursorColor, 0.75f));
                    canvas.drawRect(left, top, right, bottom, mBgPaint);
                }
            }
        }
    }

    private void drawKittyImages(Canvas canvas) {
        int imageCount = mMeta[GhosttyNative.META_IMAGE_COUNT];
        if (imageCount <= 0) return;

        int maxCount = Math.min(imageCount, mImagesMeta.length / GhosttyNative.IMAGE_META_STRIDE);
        for (int i = 0; i < maxCount; i++) {
            int base = i * GhosttyNative.IMAGE_META_STRIDE;
            int id = mImagesMeta[base + GhosttyNative.IMG_ID];
            int col = mImagesMeta[base + GhosttyNative.IMG_COL];
            int row = mImagesMeta[base + GhosttyNative.IMG_ROW];
            int widthPx = mImagesMeta[base + GhosttyNative.IMG_WIDTH_PX];
            int heightPx = mImagesMeta[base + GhosttyNative.IMG_HEIGHT_PX];
            int srcX = mImagesMeta[base + GhosttyNative.IMG_SRC_X];
            int srcY = mImagesMeta[base + GhosttyNative.IMG_SRC_Y];
            int srcW = mImagesMeta[base + GhosttyNative.IMG_SRC_WIDTH];
            int srcH = mImagesMeta[base + GhosttyNative.IMG_SRC_HEIGHT];
            int fullW = mImagesMeta[base + GhosttyNative.IMG_FULL_WIDTH];
            int fullH = mImagesMeta[base + GhosttyNative.IMG_FULL_HEIGHT];
            int pixelOff = mImagesMeta[base + GhosttyNative.IMG_PIXEL_OFFSET];
            int pixelLen = mImagesMeta[base + GhosttyNative.IMG_PIXEL_LEN];

            if (widthPx <= 0 || heightPx <= 0 || fullW <= 0 || fullH <= 0) continue;

            Bitmap bmp = mBitmapCache.get(id);
            if (pixelLen > 0 && pixelOff + pixelLen <= mImagePixels.length) {
                if (bmp == null || bmp.getWidth() != fullW || bmp.getHeight() != fullH) {
                    if (bmp != null) bmp.recycle();
                    bmp = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888);
                    mBitmapCache.put(id, bmp);
                }
                ByteBuffer buf = ByteBuffer.wrap(mImagePixels, pixelOff, pixelLen);
                bmp.copyPixelsFromBuffer(buf);
            }
            if (bmp == null) continue;

            mSrcRect.set(srcX, srcY, srcX + srcW, srcY + srcH);
            float dstLeft = mPaddingX + col * mFontWidth;
            float dstTop = mPaddingY + row * mFontLineSpacing;
            mDstRect.set(dstLeft, dstTop, dstLeft + widthPx, dstTop + heightPx);
            canvas.drawBitmap(bmp, mSrcRect, mDstRect, mImagePaint);
        }
    }

    private String extractCellText(int codepoint, int utf8Info) {
        int utf8Len = (utf8Info >>> 24) & 0xFF;
        int utf8Off = utf8Info & 0x00FFFFFF;
        if (utf8Len > 0 && utf8Off + utf8Len <= mUtf8.length) {
            return new String(mUtf8, utf8Off, utf8Len, StandardCharsets.UTF_8);
        }
        if (codepoint <= 0 || codepoint == ' ') return null;
        if (!Character.isValidCodePoint(codepoint)) return "\uFFFD";
        return new String(Character.toChars(codepoint));
    }

    private static int applyOpacity(int argb, float opacity) {
        if (opacity >= 0.999f) return argb;
        int a = Math.round(((argb >>> 24) & 0xFF) * opacity);
        return (a << 24) | (argb & 0x00FFFFFF);
    }
}
