#include <jni.h>
#include <android/log.h>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <vector>

#include <ghostty/vt.h>

#define LOG_TAG "GhosttyJNI"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// Must match GhosttyNative.java constants
constexpr int META_COLS = 0;
constexpr int META_ROWS = 1;
constexpr int META_DIRTY = 2;
constexpr int META_CURSOR_VISIBLE = 3;
constexpr int META_CURSOR_X = 4;
constexpr int META_CURSOR_Y = 5;
constexpr int META_CURSOR_STYLE = 6;
constexpr int META_CURSOR_BLINKING = 7;
constexpr int META_CURSOR_WIDE_TAIL = 8;
constexpr int META_DEFAULT_FG = 9;
constexpr int META_DEFAULT_BG = 10;
constexpr int META_CURSOR_COLOR = 11;
constexpr int META_UTF8_BYTES_USED = 12;
constexpr int META_IMAGE_COUNT = 13;
constexpr int META_IMAGE_PIXELS_USED = 14;
constexpr int META_PALETTE_OFFSET = 16;
constexpr int META_MIN_SIZE = 16 + 256;

constexpr int CELL_STRIDE = 5;
constexpr int IMAGE_META_STRIDE = 14;

// Mouse mode bitmask constants (must match GhosttyNative.java)
constexpr int MOUSE_MODE_X10 = 1 << 0;
constexpr int MOUSE_MODE_NORMAL = 1 << 1;
constexpr int MOUSE_MODE_BUTTON = 1 << 2;
constexpr int MOUSE_MODE_ANY = 1 << 3;
constexpr int MOUSE_FORMAT_SGR = 1 << 4;
constexpr int MOUSE_FORMAT_UTF8 = 1 << 5;
constexpr int MOUSE_FORMAT_URXVT = 1 << 6;
constexpr int MOUSE_FORMAT_SGR_PIXELS = 1 << 7;

struct GhosttyContext {
    JavaVM* jvm = nullptr;
    jobject callback = nullptr;

    jmethodID mid_onWritePty = nullptr;
    jmethodID mid_onTitleChanged = nullptr;
    jmethodID mid_onBell = nullptr;
    jmethodID mid_onClipboardWrite = nullptr;
    jmethodID mid_onPwdChanged = nullptr;

    GhosttyTerminal terminal = nullptr;
    GhosttyRenderState render_state = nullptr;
    GhosttyRenderStateRowIterator row_iter = nullptr;
    GhosttyRenderStateRowCells row_cells = nullptr;
    GhosttyRenderStateImageIterator image_iter = nullptr;
    GhosttyKeyEncoder key_encoder = nullptr;
    GhosttyKeyEvent key_event = nullptr;
};

inline int32_t rgb_to_argb(GhosttyColorRgb c) {
    return static_cast<int32_t>(
        0xFF000000u |
        (static_cast<uint32_t>(c.r) << 16) |
        (static_cast<uint32_t>(c.g) << 8) |
        static_cast<uint32_t>(c.b));
}

JNIEnv* get_env(JavaVM* jvm, bool* did_attach) {
    *did_attach = false;
    if (!jvm) return nullptr;
    JNIEnv* env = nullptr;
    jint res = jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (res == JNI_EDETACHED) {
        if (jvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            *did_attach = true;
            return env;
        }
        return nullptr;
    }
    return (res == JNI_OK) ? env : nullptr;
}

void release_env(JavaVM* jvm, bool did_attach) {
    if (did_attach && jvm) {
        jvm->DetachCurrentThread();
    }
}

jstring make_jstring_from_ghostty(JNIEnv* env, GhosttyString s) {
    if (!s.ptr || s.len == 0) {
        return env->NewStringUTF("");
    }
    std::vector<char> tmp(s.len + 1);
    std::memcpy(tmp.data(), s.ptr, s.len);
    tmp[s.len] = '\0';
    return env->NewStringUTF(tmp.data());
}

void on_write_pty(GhosttyTerminal /*terminal*/, void* userdata, const uint8_t* data, size_t len) {
    auto* ctx = static_cast<GhosttyContext*>(userdata);
    if (!ctx || !ctx->callback || !ctx->mid_onWritePty || !data || len == 0) return;

    bool attached = false;
    JNIEnv* env = get_env(ctx->jvm, &attached);
    if (!env) return;

    jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
    if (arr) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
        env->CallVoidMethod(ctx->callback, ctx->mid_onWritePty, arr);
        env->DeleteLocalRef(arr);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    release_env(ctx->jvm, attached);
}

void on_title_changed(GhosttyTerminal terminal, void* userdata) {
    auto* ctx = static_cast<GhosttyContext*>(userdata);
    if (!ctx || !ctx->callback || !ctx->mid_onTitleChanged) return;

    GhosttyString title = {};
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_TITLE, &title) != GHOSTTY_SUCCESS) {
        return;
    }

    bool attached = false;
    JNIEnv* env = get_env(ctx->jvm, &attached);
    if (!env) return;

    jstring jtitle = make_jstring_from_ghostty(env, title);
    if (jtitle) {
        env->CallVoidMethod(ctx->callback, ctx->mid_onTitleChanged, jtitle);
        env->DeleteLocalRef(jtitle);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    release_env(ctx->jvm, attached);
}

void on_bell(GhosttyTerminal /*terminal*/, void* userdata) {
    auto* ctx = static_cast<GhosttyContext*>(userdata);
    if (!ctx || !ctx->callback || !ctx->mid_onBell) return;

    bool attached = false;
    JNIEnv* env = get_env(ctx->jvm, &attached);
    if (!env) return;

    env->CallVoidMethod(ctx->callback, ctx->mid_onBell);
    if (env->ExceptionCheck()) env->ExceptionClear();
    release_env(ctx->jvm, attached);
}

void on_clipboard_write(GhosttyTerminal /*terminal*/, void* userdata, const GhosttyClipboardWrite* write) {
    if (!write) return;
    GhosttyClipboardWriteReply reply = {};
    reply.size = sizeof(GhosttyClipboardWriteReply);
    reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_UNSUPPORTED;
    reply.remember = false;

    auto* ctx = static_cast<GhosttyContext*>(userdata);
    if (!ctx || !ctx->callback || !ctx->mid_onClipboardWrite) {
        if (write->reply) write->reply(write, &reply);
        return;
    }

    bool attached = false;
    JNIEnv* env = get_env(ctx->jvm, &attached);
    if (!env) {
        if (write->reply) write->reply(write, &reply);
        return;
    }

    if (write->contents_len == 0 || !write->contents) {
        env->CallVoidMethod(ctx->callback, ctx->mid_onClipboardWrite,
                            static_cast<jint>(write->location), nullptr, nullptr);
    } else {
        // Prefer text/plain if available, otherwise take the first representation
        const GhosttyClipboardContent* chosen = &write->contents[0];
        for (size_t i = 0; i < write->contents_len; ++i) {
            const auto& c = write->contents[i];
            if (c.mime.ptr && c.mime.len >= 10 &&
                std::memcmp(c.mime.ptr, "text/plain", 10) == 0) {
                chosen = &c;
                break;
            }
        }
        jstring jmime = make_jstring_from_ghostty(env, chosen->mime);
        jbyteArray jdata = nullptr;
        if (chosen->data.ptr && chosen->data.len > 0) {
            jdata = env->NewByteArray(static_cast<jsize>(chosen->data.len));
            if (jdata) {
                env->SetByteArrayRegion(jdata, 0, static_cast<jsize>(chosen->data.len),
                                        reinterpret_cast<const jbyte*>(chosen->data.ptr));
            }
        } else {
            jdata = env->NewByteArray(0);
        }
        env->CallVoidMethod(ctx->callback, ctx->mid_onClipboardWrite,
                            static_cast<jint>(write->location), jmime, jdata);
        if (jmime) env->DeleteLocalRef(jmime);
        if (jdata) env->DeleteLocalRef(jdata);
    }

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    } else {
        reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
    }

    if (write->reply) {
        write->reply(write, &reply);
    }
    release_env(ctx->jvm, attached);
}

void on_pwd_changed(GhosttyTerminal terminal, void* userdata) {
    auto* ctx = static_cast<GhosttyContext*>(userdata);
    if (!ctx || !ctx->callback || !ctx->mid_onPwdChanged) return;

    GhosttyString pwd = {};
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_PWD, &pwd) != GHOSTTY_SUCCESS) {
        return;
    }

    bool attached = false;
    JNIEnv* env = get_env(ctx->jvm, &attached);
    if (!env) return;

    jstring jpwd = make_jstring_from_ghostty(env, pwd);
    if (jpwd) {
        env->CallVoidMethod(ctx->callback, ctx->mid_onPwdChanged, jpwd);
        env->DeleteLocalRef(jpwd);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    release_env(ctx->jvm, attached);
}

bool query_mode(GhosttyTerminal terminal, GhosttyMode mode) {
    GhosttyTerminalModeConfig cfg = {};
    cfg.mode = mode;
    cfg.value = false;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_MODE, &cfg) == GHOSTTY_SUCCESS) {
        return cfg.value;
    }
    return false;
}

void destroy_context(JNIEnv* env, GhosttyContext* ctx) {
    if (!ctx) return;
    if (ctx->key_event) ghostty_key_event_free(ctx->key_event);
    if (ctx->key_encoder) ghostty_key_encoder_free(ctx->key_encoder);
    if (ctx->image_iter) ghostty_render_state_image_iterator_free(ctx->image_iter);
    if (ctx->row_cells) ghostty_render_state_row_cells_free(ctx->row_cells);
    if (ctx->row_iter) ghostty_render_state_row_iterator_free(ctx->row_iter);
    if (ctx->render_state) ghostty_render_state_free(ctx->render_state);
    if (ctx->terminal) ghostty_terminal_free(ctx->terminal);
    if (ctx->callback && env) env->DeleteGlobalRef(ctx->callback);
    delete ctx;
}

size_t copy_pixels_as_rgba(const uint8_t* src, size_t src_len,
                           GhosttyKittyImageFormat fmt,
                           uint32_t width, uint32_t height,
                           uint8_t* dst, size_t dst_cap) {
    size_t pixel_count = static_cast<size_t>(width) * static_cast<size_t>(height);
    size_t rgba_len = pixel_count * 4;
    if (rgba_len > dst_cap) return 0;

    switch (fmt) {
        case GHOSTTY_KITTY_IMAGE_FORMAT_RGBA: {
            if (src_len < rgba_len) return 0;
            std::memcpy(dst, src, rgba_len);
            return rgba_len;
        }
        case GHOSTTY_KITTY_IMAGE_FORMAT_RGB: {
            if (src_len < pixel_count * 3) return 0;
            for (size_t i = 0; i < pixel_count; ++i) {
                dst[i * 4 + 0] = src[i * 3 + 0];
                dst[i * 4 + 1] = src[i * 3 + 1];
                dst[i * 4 + 2] = src[i * 3 + 2];
                dst[i * 4 + 3] = 255;
            }
            return rgba_len;
        }
        case GHOSTTY_KITTY_IMAGE_FORMAT_GRAY_ALPHA: {
            if (src_len < pixel_count * 2) return 0;
            for (size_t i = 0; i < pixel_count; ++i) {
                uint8_t g = src[i * 2 + 0];
                dst[i * 4 + 0] = g;
                dst[i * 4 + 1] = g;
                dst[i * 4 + 2] = g;
                dst[i * 4 + 3] = src[i * 2 + 1];
            }
            return rgba_len;
        }
        case GHOSTTY_KITTY_IMAGE_FORMAT_GRAY: {
            if (src_len < pixel_count) return 0;
            for (size_t i = 0; i < pixel_count; ++i) {
                uint8_t g = src[i];
                dst[i * 4 + 0] = g;
                dst[i * 4 + 1] = g;
                dst[i * 4 + 2] = g;
                dst[i * 4 + 3] = 255;
            }
            return rgba_len;
        }
        default:
            return 0;
    }
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_termux_terminal_GhosttyNative_nativeCreate(
        JNIEnv* env, jclass /*clazz*/,
        jint cols, jint rows, jint cellWidthPx, jint cellHeightPx,
        jobject callback) {
    if (cols <= 0 || rows <= 0) return 0;

    auto* ctx = new GhosttyContext();
    if (env->GetJavaVM(&ctx->jvm) != JNI_OK) {
        delete ctx;
        return 0;
    }

    if (callback) {
        ctx->callback = env->NewGlobalRef(callback);
        jclass cbClass = env->GetObjectClass(callback);
        if (cbClass) {
            ctx->mid_onWritePty = env->GetMethodID(cbClass, "onWritePty", "([B)V");
            ctx->mid_onTitleChanged = env->GetMethodID(cbClass, "onTitleChanged", "(Ljava/lang/String;)V");
            ctx->mid_onBell = env->GetMethodID(cbClass, "onBell", "()V");
            ctx->mid_onClipboardWrite = env->GetMethodID(cbClass, "onClipboardWrite", "(ILjava/lang/String;[B)V");
            ctx->mid_onPwdChanged = env->GetMethodID(cbClass, "onPwdChanged", "(Ljava/lang/String;)V");
            env->DeleteLocalRef(cbClass);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            destroy_context(env, ctx);
            return 0;
        }
    }

    if (ghostty_terminal_new(nullptr, &ctx->terminal,
                             static_cast<uint16_t>(cols),
                             static_cast<uint16_t>(rows)) != GHOSTTY_SUCCESS) {
        LOGE("ghostty_terminal_new failed");
        destroy_context(env, ctx);
        return 0;
    }

    if (cellWidthPx > 0 && cellHeightPx > 0) {
        ghostty_terminal_resize(ctx->terminal,
                                static_cast<uint16_t>(cols),
                                static_cast<uint16_t>(rows),
                                static_cast<uint32_t>(cellWidthPx),
                                static_cast<uint32_t>(cellHeightPx));
    }

    // Wire terminal userdata & callbacks
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_USERDATA, ctx);
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_WRITE_PTY,
                         reinterpret_cast<const void*>(on_write_pty));
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_TITLE_CHANGED,
                         reinterpret_cast<const void*>(on_title_changed));
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_BELL,
                         reinterpret_cast<const void*>(on_bell));
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE,
                         reinterpret_cast<const void*>(on_clipboard_write));
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_PWD_CHANGED,
                         reinterpret_cast<const void*>(on_pwd_changed));

    // Configure Kitty graphics defaults (32 MB storage limit; file mediums off by default)
    uint64_t kitty_limit = 32ull * 1024ull * 1024ull;
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT, &kitty_limit);
    bool kitty_file = false;
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_FILE, &kitty_file);

    if (ghostty_render_state_new(nullptr, &ctx->render_state) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_iterator_new(nullptr, &ctx->row_iter) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_cells_new(nullptr, &ctx->row_cells) != GHOSTTY_SUCCESS ||
        ghostty_render_state_image_iterator_new(nullptr, &ctx->image_iter) != GHOSTTY_SUCCESS ||
        ghostty_key_encoder_new(nullptr, &ctx->key_encoder) != GHOSTTY_SUCCESS ||
        ghostty_key_event_new(nullptr, &ctx->key_event) != GHOSTTY_SUCCESS) {
        LOGE("Failed to allocate render/key objects");
        destroy_context(env, ctx);
        return 0;
    }

    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeDestroy(
        JNIEnv* env, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    destroy_context(env, ctx);
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeReset(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return;
    ghostty_terminal_reset(ctx->terminal);
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeVtWrite(
        JNIEnv* env, jclass /*clazz*/, jlong handle,
        jbyteArray data, jint offset, jint length) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal || !data || length <= 0 || offset < 0) return;

    jsize arrLen = env->GetArrayLength(data);
    if (offset + length > arrLen) return;

    // Copy to native buffer so JNI callbacks during vt_write are safe
    if (length <= 4096) {
        uint8_t buf[4096];
        env->GetByteArrayRegion(data, offset, length, reinterpret_cast<jbyte*>(buf));
        ghostty_terminal_vt_write(ctx->terminal, buf, static_cast<size_t>(length));
    } else {
        std::vector<uint8_t> buf(static_cast<size_t>(length));
        env->GetByteArrayRegion(data, offset, length, reinterpret_cast<jbyte*>(buf.data()));
        ghostty_terminal_vt_write(ctx->terminal, buf.data(), static_cast<size_t>(length));
    }
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeResize(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle,
        jint cols, jint rows, jint cellWidthPx, jint cellHeightPx) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal || cols <= 0 || rows <= 0) return;
    ghostty_terminal_resize(ctx->terminal,
                            static_cast<uint16_t>(cols),
                            static_cast<uint16_t>(rows),
                            cellWidthPx > 0 ? static_cast<uint32_t>(cellWidthPx) : 0,
                            cellHeightPx > 0 ? static_cast<uint32_t>(cellHeightPx) : 0);
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeScrollViewport(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle, jint deltaRows) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return;
    GhosttyTerminalScrollViewport behavior = {};
    behavior.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA;
    behavior.value.delta = static_cast<intptr_t>(deltaRows);
    ghostty_terminal_scroll_viewport(ctx->terminal, behavior);
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeScrollToBottom(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return;
    GhosttyTerminalScrollViewport behavior = {};
    behavior.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM;
    ghostty_terminal_scroll_viewport(ctx->terminal, behavior);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyNative_nativeIsAtBottom(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return JNI_TRUE;
    bool active = true;
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_VIEWPORT_ACTIVE, &active);
    return active ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeGetScrollbar(
        JNIEnv* env, jclass /*clazz*/, jlong handle, jlongArray outScrollbar) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal || !outScrollbar) return;
    if (env->GetArrayLength(outScrollbar) < 3) return;

    GhosttyTerminalScrollbar sb = {};
    if (ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &sb) == GHOSTTY_SUCCESS) {
        jlong vals[3] = {
            static_cast<jlong>(sb.total),
            static_cast<jlong>(sb.offset),
            static_cast<jlong>(sb.len)
        };
        env->SetLongArrayRegion(outScrollbar, 0, 3, vals);
    }
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyNative_nativeConfigureKittyGraphics(
        JNIEnv* env, jclass /*clazz*/, jlong handle,
        jlong storageLimitBytes, jboolean allowFile, jstring tempDir) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return;

    if (storageLimitBytes >= 0) {
        uint64_t limit = static_cast<uint64_t>(storageLimitBytes);
        ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT, &limit);
    }
    bool file_enabled = (allowFile == JNI_TRUE);
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_FILE, &file_enabled);

    if (tempDir) {
        const char* dir = env->GetStringUTFChars(tempDir, nullptr);
        if (dir) {
            GhosttyString s = {
                reinterpret_cast<const uint8_t*>(dir),
                std::strlen(dir)
            };
            ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_TEMP_FILE, &s);
            env->ReleaseStringUTFChars(tempDir, dir);
        }
    } else {
        ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_TEMP_FILE, nullptr);
    }
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyNative_nativeEncodeKey(
        JNIEnv* env, jclass /*clazz*/, jlong handle,
        jint action, jint keyCode, jint mods, jint consumedMods,
        jboolean composing, jstring utf8, jint unshiftedCodepoint,
        jbyteArray outBuf) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal || !ctx->key_encoder || !ctx->key_event || !outBuf) return -1;

    ghostty_key_encoder_set_from_terminal(ctx->key_encoder, ctx->terminal);

    ghostty_key_event_set_action(ctx->key_event, static_cast<GhosttyKeyAction>(action));
    ghostty_key_event_set_key(ctx->key_event, static_cast<GhosttyKey>(keyCode));
    ghostty_key_event_set_mods(ctx->key_event, static_cast<GhosttyMods>(mods));
    ghostty_key_event_set_consumed_mods(ctx->key_event, static_cast<GhosttyMods>(consumedMods));
    ghostty_key_event_set_composing(ctx->key_event, composing == JNI_TRUE);
    ghostty_key_event_set_unshifted_codepoint(ctx->key_event, static_cast<uint32_t>(unshiftedCodepoint));

    const char* utf8_chars = nullptr;
    if (utf8) {
        utf8_chars = env->GetStringUTFChars(utf8, nullptr);
        GhosttyString s = {
            reinterpret_cast<const uint8_t*>(utf8_chars),
            utf8_chars ? std::strlen(utf8_chars) : 0
        };
        ghostty_key_event_set_utf8(ctx->key_event, s);
    } else {
        GhosttyString empty = { nullptr, 0 };
        ghostty_key_event_set_utf8(ctx->key_event, empty);
    }

    jsize outCap = env->GetArrayLength(outBuf);
    uint8_t stackBuf[256];
    std::vector<uint8_t> heapBuf;
    uint8_t* dst = stackBuf;
    size_t dstCap = sizeof(stackBuf);
    if (static_cast<size_t>(outCap) > dstCap) {
        heapBuf.resize(static_cast<size_t>(outCap));
        dst = heapBuf.data();
        dstCap = heapBuf.size();
    } else {
        dstCap = static_cast<size_t>(outCap);
    }

    size_t written = 0;
    GhosttyResult res = ghostty_key_encoder_encode(
        ctx->key_encoder, ctx->key_event, dst, dstCap, &written);

    if (utf8 && utf8_chars) {
        env->ReleaseStringUTFChars(utf8, utf8_chars);
    }

    if (res != GHOSTTY_SUCCESS) {
        return -1;
    }
    if (written > 0) {
        env->SetByteArrayRegion(outBuf, 0, static_cast<jsize>(written),
                                reinterpret_cast<const jbyte*>(dst));
    }
    return static_cast<jint>(written);
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyNative_nativeGetKittyKeyboardFlags(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return 0;
    GhosttyKittyKeyFlags flags = 0;
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_KITTY_KEYBOARD_FLAGS, &flags);
    return static_cast<jint>(flags);
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyNative_nativeGetCursorStyle(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->render_state) return GHOSTTY_CURSOR_STYLE_BLOCK;
    GhosttyCursorStyle style = GHOSTTY_CURSOR_STYLE_BLOCK;
    ghostty_render_state_get(ctx->render_state, GHOSTTY_RENDER_STATE_DATA_CURSOR_VISUAL_STYLE, &style);
    return static_cast<jint>(style);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyNative_nativeIsCursorVisible(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return JNI_TRUE;
    bool visible = true;
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_CURSOR_VISIBLE, &visible);
    return visible ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyNative_nativeIsAlternateScreen(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return JNI_FALSE;
    GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen);
    return (screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyNative_nativeGetMouseMode(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal) return 0;

    bool tracking = false;
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &tracking);
    if (!tracking) return 0;

    int mode = 0;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_EVENT_X10)) mode |= MOUSE_MODE_X10;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_EVENT_NORMAL)) mode |= MOUSE_MODE_NORMAL;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_EVENT_BUTTON)) mode |= MOUSE_MODE_BUTTON;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_EVENT_ANY)) mode |= MOUSE_MODE_ANY;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_FORMAT_SGR)) mode |= MOUSE_FORMAT_SGR;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_FORMAT_UTF8)) mode |= MOUSE_FORMAT_UTF8;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_FORMAT_URXVT)) mode |= MOUSE_FORMAT_URXVT;
    if (query_mode(ctx->terminal, GHOSTTY_MODE_MOUSE_FORMAT_SGR_PIXELS)) mode |= MOUSE_FORMAT_SGR_PIXELS;
    return static_cast<jint>(mode);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyNative_nativeRenderUpdate(
        JNIEnv* env, jclass /*clazz*/, jlong handle,
        jintArray outMeta, jintArray outCells, jbyteArray outUtf8,
        jintArray outImagesMeta, jbyteArray outImagePixels) {
    auto* ctx = reinterpret_cast<GhosttyContext*>(handle);
    if (!ctx || !ctx->terminal || !ctx->render_state || !outMeta) return JNI_FALSE;
    if (env->GetArrayLength(outMeta) < META_MIN_SIZE) return JNI_FALSE;

    if (ghostty_render_state_update(ctx->render_state, ctx->terminal) != GHOSTTY_SUCCESS) {
        return JNI_FALSE;
    }

    uint16_t cols = 0;
    uint16_t rows = 0;
    GhosttyRenderStateDirty dirty = GHOSTTY_RENDER_STATE_DIRTY_FALSE;
    GhosttyRenderStateCursor cursor = {};
    cursor.size = sizeof(GhosttyRenderStateCursor);
    GhosttyRenderStateColors colors = {};
    colors.size = sizeof(GhosttyRenderStateColors);

    ghostty_render_state_get(ctx->render_state, GHOSTTY_RENDER_STATE_DATA_COLS, &cols);
    ghostty_render_state_get(ctx->render_state, GHOSTTY_RENDER_STATE_DATA_ROWS, &rows);
    ghostty_render_state_get(ctx->render_state, GHOSTTY_RENDER_STATE_DATA_DIRTY, &dirty);
    ghostty_render_state_get(ctx->render_state, GHOSTTY_RENDER_STATE_DATA_CURSOR, &cursor);
    ghostty_render_state_get(ctx->render_state, GHOSTTY_RENDER_STATE_DATA_COLORS, &colors);

    jint meta[META_MIN_SIZE] = {};
    meta[META_COLS] = static_cast<jint>(cols);
    meta[META_ROWS] = static_cast<jint>(rows);
    meta[META_DIRTY] = static_cast<jint>(dirty);
    meta[META_CURSOR_VISIBLE] = (cursor.visible && cursor.viewport_has_value) ? 1 : 0;
    meta[META_CURSOR_X] = cursor.viewport_has_value ? static_cast<jint>(cursor.viewport_x) : 0;
    meta[META_CURSOR_Y] = cursor.viewport_has_value ? static_cast<jint>(cursor.viewport_y) : 0;
    meta[META_CURSOR_STYLE] = static_cast<jint>(cursor.visual_style);
    meta[META_CURSOR_BLINKING] = cursor.blinking ? 1 : 0;
    meta[META_CURSOR_WIDE_TAIL] = (cursor.viewport_has_value && cursor.wide_tail) ? 1 : 0;
    meta[META_DEFAULT_FG] = rgb_to_argb(colors.foreground);
    meta[META_DEFAULT_BG] = rgb_to_argb(colors.background);
    meta[META_CURSOR_COLOR] = colors.cursor_has_value ? rgb_to_argb(colors.cursor) : 0;
    for (int i = 0; i < 256; ++i) {
        meta[META_PALETTE_OFFSET + i] = rgb_to_argb(colors.palette[i]);
    }

    int utf8_used = 0;
    int utf8_cap = outUtf8 ? env->GetArrayLength(outUtf8) : 0;
    std::vector<uint8_t> utf8_buf;
    if (utf8_cap > 0) utf8_buf.resize(static_cast<size_t>(utf8_cap));

    // Pack cells if outCells is large enough
    size_t total_cells = static_cast<size_t>(cols) * static_cast<size_t>(rows);
    int cells_cap = outCells ? env->GetArrayLength(outCells) : 0;
    if (outCells && total_cells > 0 &&
        static_cast<size_t>(cells_cap) >= total_cells * CELL_STRIDE) {
        std::vector<jint> cells_buf(total_cells * CELL_STRIDE, 0);

        if (ghostty_render_state_get(ctx->render_state,
                                     GHOSTTY_RENDER_STATE_DATA_ROW_ITERATOR,
                                     &ctx->row_iter) == GHOSTTY_SUCCESS) {
            int row_idx = 0;
            while (ghostty_render_state_row_iterator_next(ctx->row_iter) && row_idx < rows) {
                if (ghostty_render_state_row_get(ctx->row_iter,
                                                 GHOSTTY_RENDER_STATE_ROW_DATA_CELLS,
                                                 &ctx->row_cells) == GHOSTTY_SUCCESS) {
                    int col_idx = 0;
                    while (ghostty_render_state_row_cells_next(ctx->row_cells) && col_idx < cols) {
                        GhosttyCell raw_cell = 0;
                        ghostty_render_state_row_cells_get(
                            ctx->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_RAW, &raw_cell);

                        uint32_t codepoint = 0;
                        GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW;
                        ghostty_cell_get(raw_cell, GHOSTTY_CELL_DATA_CODEPOINT, &codepoint);
                        ghostty_cell_get(raw_cell, GHOSTTY_CELL_DATA_WIDE, &wide);

                        GhosttyColorRgb fg = colors.foreground;
                        if (ghostty_render_state_row_cells_get(
                                ctx->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_FG_COLOR, &fg) != GHOSTTY_SUCCESS) {
                            fg = colors.foreground;
                        }
                        GhosttyColorRgb bg = colors.background;
                        if (ghostty_render_state_row_cells_get(
                                ctx->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_BG_COLOR, &bg) != GHOSTTY_SUCCESS) {
                            bg = colors.background;
                        }

                        GhosttyStyle style = {};
                        bool has_styling = false;
                        ghostty_render_state_row_cells_get(
                            ctx->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_HAS_STYLING, &has_styling);
                        if (has_styling) {
                            ghostty_render_state_row_cells_get(
                                ctx->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_STYLE, &style);
                        }

                        bool selected = false;
                        ghostty_render_state_row_cells_get(
                            ctx->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_SELECTED, &selected);

                        uint32_t packed_flags =
                            (static_cast<uint32_t>(style.flags) & 0xFFFFu) |
                            ((static_cast<uint32_t>(wide) & 0x3u) << 16) |
                            (selected ? (1u << 18) : 0u);

                        uint32_t utf8_info = 0;
                        uint32_t graphemes_len = 0;
                        ghostty_render_state_row_cells_get(
                            ctx->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_LEN, &graphemes_len);
                        if (graphemes_len > 1 && utf8_cap > utf8_used) {
                            GhosttyBuffer gbuf = {
                                utf8_buf.data() + utf8_used,
                                static_cast<size_t>(utf8_cap - utf8_used),
                                0
                            };
                            if (ghostty_render_state_row_cells_get(
                                    ctx->row_cells,
                                    GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_UTF8,
                                    &gbuf) == GHOSTTY_SUCCESS && gbuf.len > 0 && gbuf.len <= 255) {
                                utf8_info = (static_cast<uint32_t>(gbuf.len) << 24) |
                                            (static_cast<uint32_t>(utf8_used) & 0x00FFFFFFu);
                                utf8_used += static_cast<int>(gbuf.len);
                            }
                        }

                        size_t base = (static_cast<size_t>(row_idx) * cols + col_idx) * CELL_STRIDE;
                        cells_buf[base + 0] = static_cast<jint>(codepoint);
                        cells_buf[base + 1] = rgb_to_argb(fg);
                        cells_buf[base + 2] = rgb_to_argb(bg);
                        cells_buf[base + 3] = static_cast<jint>(packed_flags);
                        cells_buf[base + 4] = static_cast<jint>(utf8_info);
                        ++col_idx;
                    }
                }
                ++row_idx;
            }
        }

        env->SetIntArrayRegion(outCells, 0,
                               static_cast<jsize>(total_cells * CELL_STRIDE),
                               cells_buf.data());
        if (outUtf8 && utf8_used > 0) {
            env->SetByteArrayRegion(outUtf8, 0, utf8_used,
                                    reinterpret_cast<const jbyte*>(utf8_buf.data()));
        }
    }

    // Pack Kitty graphics placements if buffers provided
    int img_count = 0;
    int img_pixels_used = 0;
    if (outImagesMeta && env->GetArrayLength(outImagesMeta) >= IMAGE_META_STRIDE) {
        int max_images = env->GetArrayLength(outImagesMeta) / IMAGE_META_STRIDE;
        int pixels_cap = outImagePixels ? env->GetArrayLength(outImagePixels) : 0;
        std::vector<jint> img_meta_buf;
        std::vector<uint8_t> img_pixels_buf;
        if (pixels_cap > 0) img_pixels_buf.resize(static_cast<size_t>(pixels_cap));

        GhosttyKittyGraphics kitty_gfx = nullptr;
        ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_KITTY_GRAPHICS, &kitty_gfx);

        if (ghostty_render_state_get(ctx->render_state,
                                     GHOSTTY_RENDER_STATE_DATA_IMAGE_ITERATOR,
                                     &ctx->image_iter) == GHOSTTY_SUCCESS) {
            while (ghostty_render_state_image_iterator_next(ctx->image_iter) &&
                   img_count < max_images) {
                uint32_t image_id = 0;
                int32_t vcol = 0, vrow = 0;
                uint32_t px_w = 0, px_h = 0;
                uint32_t src_x = 0, src_y = 0, src_w = 0, src_h = 0;
                GhosttyImageLayer layer = GHOSTTY_IMAGE_LAYER_BELOW_TEXT;

                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_IMAGE_ID, &image_id);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_COL, &vcol);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_ROW, &vrow);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_WIDTH, &px_w);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_HEIGHT, &px_h);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_X, &src_x);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_Y, &src_y);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_WIDTH, &src_w);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_HEIGHT, &src_h);
                ghostty_render_state_image_get(ctx->image_iter, GHOSTTY_RENDER_STATE_IMAGE_DATA_LAYER, &layer);

                uint32_t img_w = 0, img_h = 0;
                int px_offset = img_pixels_used;
                int px_len = 0;
                if (kitty_gfx && image_id != 0) {
                    GhosttyKittyGraphicsImage img = ghostty_kitty_graphics_image(kitty_gfx, image_id);
                    if (img) {
                        GhosttyKittyImageFormat fmt = GHOSTTY_KITTY_IMAGE_FORMAT_RGBA;
                        GhosttyString pixels = {};
                        ghostty_kitty_graphics_image_get(img, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_WIDTH, &img_w);
                        ghostty_kitty_graphics_image_get(img, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_HEIGHT, &img_h);
                        ghostty_kitty_graphics_image_get(img, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_FORMAT, &fmt);
                        if (outImagePixels && pixels_cap > img_pixels_used &&
                            ghostty_kitty_graphics_image_get(img, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_PIXELS, &pixels) == GHOSTTY_SUCCESS) {
                            size_t written = copy_pixels_as_rgba(
                                pixels.ptr, pixels.len, fmt, img_w, img_h,
                                img_pixels_buf.data() + img_pixels_used,
                                static_cast<size_t>(pixels_cap - img_pixels_used));
                            px_len = static_cast<int>(written);
                            img_pixels_used += px_len;
                        }
                    }
                }

                img_meta_buf.push_back(static_cast<jint>(image_id));
                img_meta_buf.push_back(static_cast<jint>(vcol));
                img_meta_buf.push_back(static_cast<jint>(vrow));
                img_meta_buf.push_back(static_cast<jint>(px_w));
                img_meta_buf.push_back(static_cast<jint>(px_h));
                img_meta_buf.push_back(static_cast<jint>(src_x));
                img_meta_buf.push_back(static_cast<jint>(src_y));
                img_meta_buf.push_back(static_cast<jint>(src_w));
                img_meta_buf.push_back(static_cast<jint>(src_h));
                img_meta_buf.push_back(static_cast<jint>(img_w));
                img_meta_buf.push_back(static_cast<jint>(img_h));
                img_meta_buf.push_back(static_cast<jint>(px_offset));
                img_meta_buf.push_back(static_cast<jint>(px_len));
                img_meta_buf.push_back(static_cast<jint>(layer));
                ++img_count;
            }
        }

        if (img_count > 0) {
            env->SetIntArrayRegion(outImagesMeta, 0, img_count * IMAGE_META_STRIDE, img_meta_buf.data());
        }
        if (outImagePixels && img_pixels_used > 0) {
            env->SetByteArrayRegion(outImagePixels, 0, img_pixels_used,
                                    reinterpret_cast<const jbyte*>(img_pixels_buf.data()));
        }
    }

    meta[META_UTF8_BYTES_USED] = utf8_used;
    meta[META_IMAGE_COUNT] = img_count;
    meta[META_IMAGE_PIXELS_USED] = img_pixels_used;
    env->SetIntArrayRegion(outMeta, 0, META_MIN_SIZE, meta);

    ghostty_render_state_clean(ctx->render_state);
    return JNI_TRUE;
}

} // extern "C"
