package com.termux.view;

/**
 * Pure Java math and vertex-buffer packing helpers for {@link GhosttyGlRenderer}.
 * Kept free of Android GL imports so it can be unit-tested directly on the JVM.
 */
public final class GhosttyGlMath {

    public static final int VERTEX_FLOATS = 4; // [ndcX, ndcY, u, v]
    public static final int QUAD_VERTEX_COUNT = 6; // 2 triangles
    public static final int QUAD_FLOATS = VERTEX_FLOATS * QUAD_VERTEX_COUNT;

    private GhosttyGlMath() {}

    /**
     * Converts an ARGB integer and opacity multiplier into normalized RGBA floats.
     */
    public static void argbToRgba(int argb, float opacity, float[] out, int offset) {
        float clampedOpacity = Math.max(0f, Math.min(1f, opacity));
        float a = ((argb >>> 24) & 0xFF) / 255f;
        out[offset] = ((argb >>> 16) & 0xFF) / 255f;
        out[offset + 1] = ((argb >>> 8) & 0xFF) / 255f;
        out[offset + 2] = (argb & 0xFF) / 255f;
        out[offset + 3] = a * clampedOpacity;
    }

    /**
     * Converts a pixel coordinate into OpenGL Normalized Device Coordinates ({@code [-1, 1]}).
     */
    public static float pixelToNdc(float px, float totalPx, boolean flipY) {
        if (totalPx <= 0f) return 0f;
        float ndc = (px / totalPx) * 2f - 1f;
        return flipY ? -ndc : ndc;
    }

    /**
     * Packs an axis-aligned quad into 6 vertices (2 triangles) with {@code [x, y, u, v]} layout.
     */
    public static void packQuad(
        float x0, float y0, float x1, float y1,
        float u0, float v0, float u1, float v1,
        float[] out, int offset) {
        // Triangle 1: (x0,y0), (x1,y0), (x0,y1)
        int i = offset;
        out[i++] = x0; out[i++] = y0; out[i++] = u0; out[i++] = v0;
        out[i++] = x1; out[i++] = y0; out[i++] = u1; out[i++] = v0;
        out[i++] = x0; out[i++] = y1; out[i++] = u0; out[i++] = v1;
        // Triangle 2: (x1,y0), (x1,y1), (x0,y1)
        out[i++] = x1; out[i++] = y0; out[i++] = u1; out[i++] = v0;
        out[i++] = x1; out[i++] = y1; out[i++] = u1; out[i++] = v1;
        out[i] = x0;   out[i + 1] = y1; out[i + 2] = u0; out[i + 3] = v1;
    }

    public static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
