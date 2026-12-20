package com.termux.view;

import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Hardware-accelerated OpenGL ES renderer foundation for Ghostty terminal frames.
 * <p>
 * Composites the terminal frame texture at display refresh rate (60/120 Hz) with
 * optional CRT scanlines and subtle phosphor glow uniforms. Uses GLES 2.0-compatible
 * GLSL so it works reliably on every Android GPU alongside GLES 3.0 contexts.
 * <p>
 * Kept alongside {@link GhosttyCanvasRenderer} (default) so users can toggle shaders
 * without risking regression on devices with quirky EGL drivers.
 */
public final class GhosttyGlRenderer implements GLSurfaceView.Renderer {

    private static final String VERTEX_SHADER =
        "attribute vec2 aPos;\n" +
        "attribute vec2 aTex;\n" +
        "varying vec2 vTex;\n" +
        "void main() {\n" +
        "    vTex = aTex;\n" +
        "    gl_Position = vec4(aPos, 0.0, 1.0);\n" +
        "}\n";

    private static final String FRAGMENT_SHADER =
        "precision mediump float;\n" +
        "varying vec2 vTex;\n" +
        "uniform sampler2D uTex;\n" +
        "uniform vec2 uResolution;\n" +
        "uniform float uScanlines;\n" +
        "uniform float uGlow;\n" +
        "void main() {\n" +
        "    vec4 base = texture2D(uTex, vTex);\n" +
        "    if (uGlow > 0.001) {\n" +
        "        vec2 px = 1.0 / max(uResolution, vec2(1.0));\n" +
        "        vec4 blur = (\n" +
        "            texture2D(uTex, vTex + vec2(px.x, 0.0)) +\n" +
        "            texture2D(uTex, vTex - vec2(px.x, 0.0)) +\n" +
        "            texture2D(uTex, vTex + vec2(0.0, px.y)) +\n" +
        "            texture2D(uTex, vTex - vec2(0.0, px.y))\n" +
        "        ) * 0.25;\n" +
        "        base.rgb += blur.rgb * uGlow;\n" +
        "    }\n" +
        "    if (uScanlines > 0.001) {\n" +
        "        float line = 0.5 + 0.5 * sin(vTex.y * uResolution.y * 3.14159265);\n" +
        "        base.rgb *= 1.0 - (uScanlines * 0.18 * line);\n" +
        "    }\n" +
        "    gl_FragColor = base;\n" +
        "}\n";

    private int mProgram = 0;
    private int mTextureId = 0;
    private int mAttrPos = -1;
    private int mAttrTex = -1;
    private int mUniformTex = -1;
    private int mUniformRes = -1;
    private int mUniformScanlines = -1;
    private int mUniformGlow = -1;

    private int mWidth = 1;
    private int mHeight = 1;

    private volatile float mScanlineStrength = 0f;
    private volatile float mGlowStrength = 0f;
    private final float[] mClearColor = new float[]{0.157f, 0.173f, 0.204f, 1.0f};

    private volatile Bitmap mPendingFrame;
    private boolean mHasTexture = false;
    private final FloatBuffer mQuadBuffer;

    public GhosttyGlRenderer() {
        float[] verts = new float[GhosttyGlMath.QUAD_FLOATS];
        GhosttyGlMath.packQuad(-1f, -1f, 1f, 1f, 0f, 1f, 1f, 0f, verts, 0);
        mQuadBuffer = ByteBuffer.allocateDirect(verts.length * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer();
        mQuadBuffer.put(verts).position(0);
    }

    public void setClearColor(int argb, float opacity) {
        GhosttyGlMath.argbToRgba(argb, opacity, mClearColor, 0);
    }

    public void setShaderEffects(float scanlineStrength, float glowStrength) {
        mScanlineStrength = GhosttyGlMath.clamp01(scanlineStrength);
        mGlowStrength = GhosttyGlMath.clamp01(glowStrength);
    }

    public void submitFrame(Bitmap frame) {
        mPendingFrame = frame;
    }

    public boolean isReady() {
        return mProgram != 0 && mTextureId != 0;
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES20.glDeleteShader(vs);
            if (fs != 0) GLES20.glDeleteShader(fs);
            mProgram = 0;
            return;
        }

        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);

        int[] linked = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        if (linked[0] == 0) {
            GLES20.glDeleteProgram(program);
            mProgram = 0;
            return;
        }

        mProgram = program;
        mAttrPos = GLES20.glGetAttribLocation(program, "aPos");
        mAttrTex = GLES20.glGetAttribLocation(program, "aTex");
        mUniformTex = GLES20.glGetUniformLocation(program, "uTex");
        mUniformRes = GLES20.glGetUniformLocation(program, "uResolution");
        mUniformScanlines = GLES20.glGetUniformLocation(program, "uScanlines");
        mUniformGlow = GLES20.glGetUniformLocation(program, "uGlow");

        int[] texIds = new int[1];
        GLES20.glGenTextures(1, texIds, 0);
        mTextureId = texIds[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mTextureId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        mHasTexture = false;
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        mWidth = Math.max(1, width);
        mHeight = Math.max(1, height);
        GLES20.glViewport(0, 0, mWidth, mHeight);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClearColor(mClearColor[0], mClearColor[1], mClearColor[2], mClearColor[3]);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        if (!isReady()) return;

        Bitmap frame = mPendingFrame;
        if (frame != null && !frame.isRecycled()) {
            mPendingFrame = null;
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mTextureId);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, frame, 0);
            mHasTexture = true;
        }
        if (!mHasTexture) return;

        GLES20.glUseProgram(mProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mTextureId);
        GLES20.glUniform1i(mUniformTex, 0);
        GLES20.glUniform2f(mUniformRes, (float) mWidth, (float) mHeight);
        GLES20.glUniform1f(mUniformScanlines, mScanlineStrength);
        GLES20.glUniform1f(mUniformGlow, mGlowStrength);

        int strideBytes = GhosttyGlMath.VERTEX_FLOATS * 4;
        mQuadBuffer.position(0);
        GLES20.glEnableVertexAttribArray(mAttrPos);
        GLES20.glVertexAttribPointer(mAttrPos, 2, GLES20.GL_FLOAT, false, strideBytes, mQuadBuffer);

        mQuadBuffer.position(2);
        GLES20.glEnableVertexAttribArray(mAttrTex);
        GLES20.glVertexAttribPointer(mAttrTex, 2, GLES20.GL_FLOAT, false, strideBytes, mQuadBuffer);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, GhosttyGlMath.QUAD_VERTEX_COUNT);

        GLES20.glDisableVertexAttribArray(mAttrPos);
        GLES20.glDisableVertexAttribArray(mAttrTex);
    }

    public void release() {
        if (mTextureId != 0) {
            int[] tex = new int[]{mTextureId};
            GLES20.glDeleteTextures(1, tex, 0);
            mTextureId = 0;
        }
        if (mProgram != 0) {
            GLES20.glDeleteProgram(mProgram);
            mProgram = 0;
        }
        mHasTexture = false;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        if (shader == 0) return 0;
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }
}
