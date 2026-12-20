package com.termux.terminal;

import android.view.KeyEvent;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

/**
 * Unit tests for {@link GhosttyKeyMapper}.
 */
public class GhosttyKeyMapperTest {

    @Test public void mapKeyCode_A_isNonZero() { Assert.assertTrue(GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_A) > 0); }
    @Test public void mapKeyCode_Z_isSequentialFromA() {
        int a = GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_A);
        int z = GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_Z);
        Assert.assertEquals(25, z - a);
    }
    @Test public void mapKeyCode_allLettersUnique() {
        Set<Integer> seen = new HashSet<>();
        for (int kc = KeyEvent.KEYCODE_A; kc <= KeyEvent.KEYCODE_Z; kc++) {
            int mapped = GhosttyKeyMapper.mapAndroidKeyCode(kc);
            Assert.assertTrue("Letter mapped to 0: " + kc, mapped > 0);
            Assert.assertTrue("Duplicate letter mapping: " + kc, seen.add(mapped));
        }
        Assert.assertEquals(26, seen.size());
    }
    @Test public void mapKeyCode_allDigitsUnique() {
        Set<Integer> seen = new HashSet<>();
        for (int kc = KeyEvent.KEYCODE_0; kc <= KeyEvent.KEYCODE_9; kc++) {
            int mapped = GhosttyKeyMapper.mapAndroidKeyCode(kc);
            Assert.assertTrue(mapped > 0);
            Assert.assertTrue(seen.add(mapped));
        }
        Assert.assertEquals(10, seen.size());
    }
    @Test public void mapKeyCode_allFunctionKeysUnique() {
        Set<Integer> seen = new HashSet<>();
        for (int kc = KeyEvent.KEYCODE_F1; kc <= KeyEvent.KEYCODE_F12; kc++) {
            int mapped = GhosttyKeyMapper.mapAndroidKeyCode(kc);
            Assert.assertTrue(mapped > 0);
            Assert.assertTrue(seen.add(mapped));
        }
        Assert.assertEquals(12, seen.size());
    }
    @Test public void mapKeyCode_allNumpadDigitsUnique() {
        Set<Integer> seen = new HashSet<>();
        for (int kc = KeyEvent.KEYCODE_NUMPAD_0; kc <= KeyEvent.KEYCODE_NUMPAD_9; kc++) {
            int mapped = GhosttyKeyMapper.mapAndroidKeyCode(kc);
            Assert.assertTrue(mapped > 0);
            Assert.assertTrue(seen.add(mapped));
        }
        Assert.assertEquals(10, seen.size());
    }
    @Test public void mapKeyCode_enter() { Assert.assertEquals(58, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_ENTER)); }
    @Test public void mapKeyCode_backspace() { Assert.assertEquals(53, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_DEL)); }
    @Test public void mapKeyCode_forwardDelete() { Assert.assertEquals(68, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_FORWARD_DEL)); }
    @Test public void mapKeyCode_tab() { Assert.assertEquals(64, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_TAB)); }
    @Test public void mapKeyCode_space() { Assert.assertEquals(63, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_SPACE)); }
    @Test public void mapKeyCode_escape() { Assert.assertEquals(120, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_ESCAPE)); }
    @Test public void mapKeyCode_arrowUp() { Assert.assertEquals(78, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_DPAD_UP)); }
    @Test public void mapKeyCode_arrowDown() { Assert.assertEquals(75, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_DPAD_DOWN)); }
    @Test public void mapKeyCode_arrowLeft() { Assert.assertEquals(76, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_DPAD_LEFT)); }
    @Test public void mapKeyCode_arrowRight() { Assert.assertEquals(77, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT)); }
    @Test public void mapKeyCode_home() { Assert.assertEquals(71, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_MOVE_HOME)); }
    @Test public void mapKeyCode_end() { Assert.assertEquals(69, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_MOVE_END)); }
    @Test public void mapKeyCode_pageUp() { Assert.assertEquals(74, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_PAGE_UP)); }
    @Test public void mapKeyCode_pageDown() { Assert.assertEquals(73, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_PAGE_DOWN)); }
    @Test public void mapKeyCode_insert() { Assert.assertEquals(72, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_INSERT)); }
    @Test public void mapKeyCode_punctuationDistinct() {
        int[] keys = {
            KeyEvent.KEYCODE_GRAVE, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS,
            KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET,
            KeyEvent.KEYCODE_BACKSLASH, KeyEvent.KEYCODE_SEMICOLON,
            KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_COMMA,
            KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_SLASH
        };
        Set<Integer> seen = new HashSet<>();
        for (int k : keys) {
            int mapped = GhosttyKeyMapper.mapAndroidKeyCode(k);
            Assert.assertTrue(mapped > 0);
            Assert.assertTrue(seen.add(mapped));
        }
        Assert.assertEquals(keys.length, seen.size());
    }
    @Test public void mapKeyCode_modifierKeysDistinct() {
        int[] keys = {
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT,
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
            KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_NUM_LOCK
        };
        Set<Integer> seen = new HashSet<>();
        for (int k : keys) {
            int mapped = GhosttyKeyMapper.mapAndroidKeyCode(k);
            Assert.assertTrue(mapped > 0);
            Assert.assertTrue(seen.add(mapped));
        }
        Assert.assertEquals(keys.length, seen.size());
    }
    @Test public void mapKeyCode_numpadOperatorsDistinct() {
        int[] keys = {
            KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_NUMPAD_SUBTRACT,
            KeyEvent.KEYCODE_NUMPAD_MULTIPLY, KeyEvent.KEYCODE_NUMPAD_DIVIDE,
            KeyEvent.KEYCODE_NUMPAD_DOT, KeyEvent.KEYCODE_NUMPAD_COMMA,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_NUMPAD_EQUALS
        };
        Set<Integer> seen = new HashSet<>();
        for (int k : keys) {
            int mapped = GhosttyKeyMapper.mapAndroidKeyCode(k);
            Assert.assertTrue(mapped > 0);
            Assert.assertTrue(seen.add(mapped));
        }
        Assert.assertEquals(keys.length, seen.size());
    }
    @Test public void mapKeyCode_unknownReturnsZero() {
        Assert.assertEquals(0, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_UNKNOWN));
        Assert.assertEquals(0, GhosttyKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_VOLUME_UP));
        Assert.assertEquals(0, GhosttyKeyMapper.mapAndroidKeyCode(-999));
    }
    @Test public void buildMods_none() {
        Assert.assertEquals(0, GhosttyKeyMapper.buildMods(false, false, false, false, false, false));
    }
    @Test public void buildMods_shiftOnly() {
        Assert.assertEquals(GhosttyNative.MOD_SHIFT, GhosttyKeyMapper.buildMods(true, false, false, false, false, false));
    }
    @Test public void buildMods_ctrlOnly() {
        Assert.assertEquals(GhosttyNative.MOD_CTRL, GhosttyKeyMapper.buildMods(false, true, false, false, false, false));
    }
    @Test public void buildMods_altOnly() {
        Assert.assertEquals(GhosttyNative.MOD_ALT, GhosttyKeyMapper.buildMods(false, false, true, false, false, false));
    }
    @Test public void buildMods_superOnly() {
        Assert.assertEquals(GhosttyNative.MOD_SUPER, GhosttyKeyMapper.buildMods(false, false, false, true, false, false));
    }
    @Test public void buildMods_capsLockOnly() {
        Assert.assertEquals(GhosttyNative.MOD_CAPS_LOCK, GhosttyKeyMapper.buildMods(false, false, false, false, true, false));
    }
    @Test public void buildMods_numLockOnly() {
        Assert.assertEquals(GhosttyNative.MOD_NUM_LOCK, GhosttyKeyMapper.buildMods(false, false, false, false, false, true));
    }
    @Test public void buildMods_allCombined() {
        int expected = GhosttyNative.MOD_SHIFT | GhosttyNative.MOD_CTRL | GhosttyNative.MOD_ALT
            | GhosttyNative.MOD_SUPER | GhosttyNative.MOD_CAPS_LOCK | GhosttyNative.MOD_NUM_LOCK;
        Assert.assertEquals(expected, GhosttyKeyMapper.buildMods(true, true, true, true, true, true));
    }
    @Test public void buildMods_ctrlShiftC_combination() {
        int expected = GhosttyNative.MOD_SHIFT | GhosttyNative.MOD_CTRL;
        Assert.assertEquals(expected, GhosttyKeyMapper.buildMods(true, true, false, false, false, false));
    }
    @Test public void encodeAndroidKey_nullBackendReturnsNull() {
        Assert.assertNull(GhosttyKeyMapper.encodeAndroidKey(
            null, GhosttyNative.KEY_ACTION_PRESS, KeyEvent.KEYCODE_A, 0, 'a', "a"));
    }
}
