package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

/**
 * ABI constant invariant and JVM-safety tests for {@link GhosttyNative} and
 * {@link GhosttyTerminalBackend}.
 */
public class GhosttyNativeAndBackendTest {

    @Test public void metaIndices_contiguousAndBelowPaletteOffset() {
        int[] indices = {
            GhosttyNative.META_COLS, GhosttyNative.META_ROWS, GhosttyNative.META_DIRTY,
            GhosttyNative.META_CURSOR_VISIBLE, GhosttyNative.META_CURSOR_X, GhosttyNative.META_CURSOR_Y,
            GhosttyNative.META_CURSOR_STYLE, GhosttyNative.META_CURSOR_BLINKING, GhosttyNative.META_CURSOR_WIDE_TAIL,
            GhosttyNative.META_DEFAULT_FG, GhosttyNative.META_DEFAULT_BG, GhosttyNative.META_CURSOR_COLOR,
            GhosttyNative.META_UTF8_BYTES_USED, GhosttyNative.META_IMAGE_COUNT, GhosttyNative.META_IMAGE_PIXELS_USED,
            GhosttyNative.META_RESERVED
        };
        for (int i = 0; i < indices.length; i++) {
            Assert.assertEquals(i, indices[i]);
            Assert.assertTrue(indices[i] < GhosttyNative.META_PALETTE_OFFSET);
        }
        Assert.assertEquals(16, GhosttyNative.META_PALETTE_OFFSET);
        Assert.assertEquals(272, GhosttyNative.META_MIN_SIZE);
    }

    @Test public void cellStride_matchesFieldCount() {
        Assert.assertEquals(5, GhosttyNative.CELL_STRIDE);
        Assert.assertEquals(0, GhosttyNative.CELL_CODEPOINT);
        Assert.assertEquals(1, GhosttyNative.CELL_FG);
        Assert.assertEquals(2, GhosttyNative.CELL_BG);
        Assert.assertEquals(3, GhosttyNative.CELL_FLAGS);
        Assert.assertEquals(4, GhosttyNative.CELL_UTF8_INFO);
    }

    @Test public void styleFlags_doNotOverlap() {
        int[] flags = {
            GhosttyNative.STYLE_FLAG_BOLD, GhosttyNative.STYLE_FLAG_ITALIC,
            GhosttyNative.STYLE_FLAG_FAINT, GhosttyNative.STYLE_FLAG_BLINK,
            GhosttyNative.STYLE_FLAG_INVERSE, GhosttyNative.STYLE_FLAG_INVISIBLE,
            GhosttyNative.STYLE_FLAG_STRIKETHROUGH, GhosttyNative.STYLE_FLAG_OVERLINE,
            GhosttyNative.STYLE_UNDERLINE_MASK, GhosttyNative.CELL_WIDE_MASK,
            GhosttyNative.CELL_FLAG_SELECTED
        };
        int combined = 0;
        for (int f : flags) {
            Assert.assertNotEquals(0, f);
            Assert.assertEquals("Flag overlap detected for: " + Integer.toHexString(f), 0, combined & f);
            combined |= f;
        }
    }

    @Test public void cellWideValues_distinctAndFitInMask() {
        int[] values = {
            GhosttyNative.CELL_WIDE_NARROW, GhosttyNative.CELL_WIDE_WIDE,
            GhosttyNative.CELL_WIDE_SPACER_TAIL, GhosttyNative.CELL_WIDE_SPACER_HEAD
        };
        Set<Integer> seen = new HashSet<>();
        for (int v : values) {
            Assert.assertTrue(v >= 0 && v <= 3);
            Assert.assertTrue(seen.add(v));
        }
        Assert.assertEquals(4, seen.size());
    }

    @Test public void imageMetaStride_matchesFieldCount() {
        Assert.assertEquals(14, GhosttyNative.IMAGE_META_STRIDE);
        int[] offsets = {
            GhosttyNative.IMG_ID, GhosttyNative.IMG_COL, GhosttyNative.IMG_ROW,
            GhosttyNative.IMG_WIDTH_PX, GhosttyNative.IMG_HEIGHT_PX,
            GhosttyNative.IMG_SRC_X, GhosttyNative.IMG_SRC_Y,
            GhosttyNative.IMG_SRC_WIDTH, GhosttyNative.IMG_SRC_HEIGHT,
            GhosttyNative.IMG_FULL_WIDTH, GhosttyNative.IMG_FULL_HEIGHT,
            GhosttyNative.IMG_PIXEL_OFFSET, GhosttyNative.IMG_PIXEL_LEN,
            GhosttyNative.IMG_LAYER
        };
        for (int i = 0; i < offsets.length; i++) {
            Assert.assertEquals(i, offsets[i]);
        }
    }

    @Test public void modBits_doNotOverlap() {
        int[] mods = {
            GhosttyNative.MOD_SHIFT, GhosttyNative.MOD_CTRL, GhosttyNative.MOD_ALT,
            GhosttyNative.MOD_SUPER, GhosttyNative.MOD_CAPS_LOCK, GhosttyNative.MOD_NUM_LOCK
        };
        int combined = 0;
        for (int m : mods) {
            Assert.assertEquals(1, Integer.bitCount(m));
            Assert.assertEquals(0, combined & m);
            combined |= m;
        }
    }

    @Test public void mouseModeBits_doNotOverlap() {
        int[] bits = {
            GhosttyNative.MOUSE_MODE_X10, GhosttyNative.MOUSE_MODE_NORMAL,
            GhosttyNative.MOUSE_MODE_BUTTON, GhosttyNative.MOUSE_MODE_ANY,
            GhosttyNative.MOUSE_FORMAT_SGR, GhosttyNative.MOUSE_FORMAT_UTF8,
            GhosttyNative.MOUSE_FORMAT_URXVT, GhosttyNative.MOUSE_FORMAT_SGR_PIXELS
        };
        Assert.assertEquals(0, GhosttyNative.MOUSE_MODE_NONE);
        int combined = 0;
        for (int b : bits) {
            Assert.assertEquals(1, Integer.bitCount(b));
            Assert.assertEquals(0, combined & b);
            combined |= b;
        }
    }

    @Test public void dirtyStates_distinct() {
        Assert.assertEquals(0, GhosttyNative.DIRTY_FALSE);
        Assert.assertEquals(1, GhosttyNative.DIRTY_PARTIAL);
        Assert.assertEquals(2, GhosttyNative.DIRTY_FULL);
    }

    @Test public void cursorStyles_distinct() {
        Assert.assertEquals(0, GhosttyNative.CURSOR_STYLE_BAR);
        Assert.assertEquals(1, GhosttyNative.CURSOR_STYLE_BLOCK);
        Assert.assertEquals(2, GhosttyNative.CURSOR_STYLE_UNDERLINE);
        Assert.assertEquals(3, GhosttyNative.CURSOR_STYLE_BLOCK_HOLLOW);
    }

    @Test public void keyActions_distinct() {
        Assert.assertEquals(0, GhosttyNative.KEY_ACTION_RELEASE);
        Assert.assertEquals(1, GhosttyNative.KEY_ACTION_PRESS);
        Assert.assertEquals(2, GhosttyNative.KEY_ACTION_REPEAT);
    }

    @Test public void clipboardLocations_distinct() {
        Assert.assertEquals(0, GhosttyNative.CLIPBOARD_STANDARD);
        Assert.assertEquals(1, GhosttyNative.CLIPBOARD_SELECTION);
        Assert.assertEquals(2, GhosttyNative.CLIPBOARD_PRIMARY);
    }

    @Test public void styleUnderlineMask_coversThreeBits() {
        Assert.assertEquals(0x7 << GhosttyNative.STYLE_UNDERLINE_SHIFT, GhosttyNative.STYLE_UNDERLINE_MASK);
    }

    @Test public void cellWideMask_coversTwoBits() {
        Assert.assertEquals(0x3 << GhosttyNative.CELL_WIDE_SHIFT, GhosttyNative.CELL_WIDE_MASK);
    }

    @Test public void backend_isAvailableFalseOnJvm() {
        Assert.assertFalse(GhosttyTerminalBackend.isAvailable());
    }

    @Test public void backend_isAvailableIsIdempotent() {
        Assert.assertEquals(GhosttyTerminalBackend.isAvailable(), GhosttyTerminalBackend.isAvailable());
    }

    @Test public void backend_createIfAvailableReturnsNullOnJvm() {
        Assert.assertNull(GhosttyTerminalBackend.createIfAvailable(80, 24, 10, 20, null));
    }

    @Test public void backend_createIfAvailableWithListenerReturnsNullOnJvm() {
        GhosttyTerminalBackend.Listener listener = new GhosttyTerminalBackend.Listener() {
            @Override public void onWritePty(byte[] data) {}
            @Override public void onTitleChanged(String title) {}
            @Override public void onBell() {}
            @Override public void onClipboardWrite(int location, String mime, byte[] data) {}
            @Override public void onPwdChanged(String pwd) {}
        };
        Assert.assertNull(GhosttyTerminalBackend.createIfAvailable(120, 40, 8, 16, listener));
    }

    @Test public void metaPaletteOffset_leavesRoomFor256Colors() {
        Assert.assertEquals(256, GhosttyNative.META_MIN_SIZE - GhosttyNative.META_PALETTE_OFFSET);
    }

    @Test public void imgLayer_isLastImageMetaField() {
        Assert.assertEquals(GhosttyNative.IMAGE_META_STRIDE - 1, GhosttyNative.IMG_LAYER);
    }

    @Test public void cellUtf8Info_isLastCellField() {
        Assert.assertEquals(GhosttyNative.CELL_STRIDE - 1, GhosttyNative.CELL_UTF8_INFO);
    }

    @Test public void styleFlagSelected_isAboveWideMask() {
        Assert.assertTrue(GhosttyNative.CELL_FLAG_SELECTED > GhosttyNative.CELL_WIDE_MASK);
    }

    @Test public void metaDefaultColors_areDistinct() {
        Assert.assertNotEquals(GhosttyNative.META_DEFAULT_FG, GhosttyNative.META_DEFAULT_BG);
        Assert.assertNotEquals(GhosttyNative.META_DEFAULT_FG, GhosttyNative.META_CURSOR_COLOR);
        Assert.assertNotEquals(GhosttyNative.META_DEFAULT_BG, GhosttyNative.META_CURSOR_COLOR);
    }
}
