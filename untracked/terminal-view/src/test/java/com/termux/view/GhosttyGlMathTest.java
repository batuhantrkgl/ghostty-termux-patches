package com.termux.view;

import org.junit.Assert;
import org.junit.Test;

public class GhosttyGlMathTest {

    @Test public void argbToRgba_convertsAndAppliesOpacity() {
        float[] out = new float[4];
        GhosttyGlMath.argbToRgba(0xFFFF8000, 0.5f, out, 0);
        Assert.assertEquals(1.0f, out[0], 0.005f);
        Assert.assertEquals(128f / 255f, out[1], 0.005f);
        Assert.assertEquals(0.0f, out[2], 0.005f);
        Assert.assertEquals(0.5f, out[3], 0.005f);
    }

    @Test public void argbToRgba_clampsOpacity() {
        float[] out = new float[4];
        GhosttyGlMath.argbToRgba(0xFFFFFFFF, 2.5f, out, 0);
        Assert.assertEquals(1.0f, out[3], 0.001f);
        GhosttyGlMath.argbToRgba(0xFFFFFFFF, -1.0f, out, 0);
        Assert.assertEquals(0.0f, out[3], 0.001f);
    }

    @Test public void pixelToNdc_mapsEdgesAndCenter() {
        Assert.assertEquals(-1.0f, GhosttyGlMath.pixelToNdc(0f, 100f, false), 0.001f);
        Assert.assertEquals(0.0f, GhosttyGlMath.pixelToNdc(50f, 100f, false), 0.001f);
        Assert.assertEquals(1.0f, GhosttyGlMath.pixelToNdc(100f, 100f, false), 0.001f);
    }

    @Test public void pixelToNdc_flipsYAndHandlesZeroTotal() {
        Assert.assertEquals(1.0f, GhosttyGlMath.pixelToNdc(0f, 100f, true), 0.001f);
        Assert.assertEquals(-1.0f, GhosttyGlMath.pixelToNdc(100f, 100f, true), 0.001f);
        Assert.assertEquals(0.0f, GhosttyGlMath.pixelToNdc(50f, 0f, false), 0.001f);
    }

    @Test public void packQuad_writesSixVerticesWithUv() {
        float[] out = new float[GhosttyGlMath.QUAD_FLOATS];
        GhosttyGlMath.packQuad(-1f, -1f, 1f, 1f, 0f, 1f, 1f, 0f, out, 0);
        Assert.assertEquals(-1f, out[0], 0.001f);
        Assert.assertEquals(-1f, out[1], 0.001f);
        Assert.assertEquals(0f, out[2], 0.001f);
        Assert.assertEquals(1f, out[3], 0.001f);
        Assert.assertEquals(1f, out[16], 0.001f);
        Assert.assertEquals(1f, out[17], 0.001f);
        Assert.assertEquals(1f, out[18], 0.001f);
        Assert.assertEquals(0f, out[19], 0.001f);
    }

    @Test public void clamp01_boundsValues() {
        Assert.assertEquals(0f, GhosttyGlMath.clamp01(-0.3f), 0.001f);
        Assert.assertEquals(0.4f, GhosttyGlMath.clamp01(0.4f), 0.001f);
        Assert.assertEquals(1f, GhosttyGlMath.clamp01(1.9f), 0.001f);
    }
}
