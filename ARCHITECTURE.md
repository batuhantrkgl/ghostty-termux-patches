# Ghostty (ghostty-termux) Architecture

`ghostty-termux` is a fork/overlay on top of upstream `termux/termux-app` (base commit `29e2f15`) that replaces the terminal emulation and rendering pipeline with **`libghostty-vt`** (compiled as a static library and exposed via JNI in `libtermux-ghostty.so`), while keeping Termux's PTY lifecycle, Android app shell, and bootstrap/package tooling.

## High-Level Data Flow

```mermaid
flowchart LR
    PTY["PTY / Shell Process (libtermux.so)"] --> TS["TerminalSession"]
    TS --> GTB["GhosttyTerminalBackend"]
    GTB --> GN["GhosttyNative (JNI)"]
    GN --> CPP["ghostty_jni.cpp (libtermux-ghostty.so)"]
    CPP --> VT["libghostty-vt.a (Zig static lib)"]
    VT -->|"callbacks: writePty, title, bell, clipboard, pwd"| CPP
    CPP -->|"nativeRenderUpdate(outMeta, outCells, outUtf8, outImages*)"| GCR["GhosttyCanvasRenderer"]
    GCR --> TV["TerminalView (ITerminalRenderer)"]
    IN["Android KeyEvent"] --> GKM["GhosttyKeyMapper"]
    GKM --> GTB
    CFG["~/.config/ghostty/config + themes"] --> GC["GhosttyConfig"]
    GC --> GCR
    GC --> TV
```

## Module & File Map

| Layer | Module / Path | Responsibility |
|---|---|---|
| **Native VT core** | `terminal-emulator/src/main/cpp/third_party/ghostty-vt/<abi>/lib/libghostty-vt.a` | Prebuilt Ghostty VT static libraries (`arm64-v8a`, `x86_64`) and C headers (`include/ghostty/vt*.h`). |
| **JNI bridge** | `terminal-emulator/src/main/cpp/ghostty_jni.cpp` | Wraps `GhosttyTerminal`, `GhosttyRenderState`, row/cell/image iterators, `GhosttyKeyEncoder`, and `GhosttyKeyEvent`. |
| **CMake build** | `terminal-emulator/src/main/cpp/CMakeLists.txt` | Builds `libtermux.so` (legacy `../jni/termux.c`, 16 KB page-size aligned) and `libtermux-ghostty.so` (`ghostty_jni.cpp` + imported `ghostty-vt`). |
| **Java JNI bindings** | `terminal-emulator/src/main/java/com/termux/terminal/GhosttyNative.java` | Loads `termux-ghostty`, defines `Callback` and ABI constants (`META_*`, `CELL_*`, `IMAGE_META_*`, `STYLE_*`, `MOD_*`, `MOUSE_*`). |
| **Managed session backend** | `terminal-emulator/src/main/java/com/termux/terminal/GhosttyTerminalBackend.java` | Thread-safe (`synchronized`) wrapper per session. Safely probes `isAvailable()` so JVM unit tests work without `libtermux-ghostty.so`. |
| **Key encoding** | `terminal-emulator/src/main/java/com/termux/terminal/GhosttyKeyMapper.java` | Translates Android `KeyEvent` keycodes & modifiers into `GhosttyKey` enum values and calls `encodeKey`. |
| **Renderer interface** | `terminal-view/src/main/java/com/termux/view/ITerminalRenderer.java` | Surface abstraction (`Canvas` now; future GLES/Vulkan backend). |
| **Canvas renderer** | `terminal-view/src/main/java/com/termux/view/GhosttyCanvasRenderer.java` | Zero-alloc `char[]` run-batched `Canvas` renderer with coalesced background rects, cached paint state, full RGB/palette colors, text styles, wide/grapheme cells, cursor, selection, and Kitty graphics RGBA8888 placements. |
| **GL renderer foundation** | `terminal-view/src/main/java/com/termux/view/GhosttyGlRenderer.java` & `GhosttyGlMath.java` | Optional OpenGL ES `GLSurfaceView.Renderer` foundation with GLES 2.0-compatible shaders, frame texture compositing, CRT scanline & phosphor glow uniforms, and pure-Java math/vertex helpers. |
| **Config & themes** | `app/src/main/java/com/termux/app/ghostty/GhosttyConfig.java` | Parses `~/.config/ghostty/config` and resolves theme files (user themes dir first, then `assets/ghostty/themes/`). |
| **Onboarding UI** | `app/src/main/java/com/termux/app/BootstrapBottomSheetDialog.java` | 2-page `BottomSheetDialog` for bootstrap installation (Page 1) and optional `pkg` update (Page 2) with live monospace logs. |
| **Settings & Theme UI** | `app/src/main/java/com/termux/app/ghostty/GhosttySettingsBottomSheetDialog.java` & `GhosttyConfigWriter.java` | Live bottom-sheet settings & theme picker that updates `~/.config/ghostty/config` in place (preserving comments/unknown keys) and triggers live reload. |
| **Notifications** | `app/src/main/java/com/termux/app/ghostty/GhosttyNotificationHelper.java` | Manages `"Ghostty Sessions"` (`InboxStyle`, Wake Lock / New Session / Exit) and `"Ghostty Alerts"` (throttled bell & background exit alerts). |
| **Theme & sheet chrome** | `app/src/main/java/com/termux/app/ghostty/GhosttyThemePalette.java` & `GhosttySheetStyle.java` | Derives UI chrome colors from active `GhosttyConfig` (dark & light themes), applies transparent `Theme.Ghostty.BottomSheetDialog`, strips Material halos, clips 24dp top corners, and runs M3 entrance animations. |
| **Command Palette & Profiles** | `app/src/main/java/com/termux/app/ghostty/GhosttyCommandPaletteDialog.java`, `GhosttyFuzzyMatcher.java`, `GhosttyProfiles.java` | Fuzzy search across actions, themes, sessions, and tab-delimited SSH/quick-command profiles (`~/.config/ghostty/profiles.conf`). |
| **In-terminal Find** | `app/src/main/java/com/termux/app/ghostty/GhosttyFindDialog.java` | Case-insensitive grid search with match stepping (`↑`/`↓`) and 1-tap line copy backed by `GhosttyTerminalBackend.findMatches(...)`. |
| **Sessions & More sheets** | `app/src/main/java/com/termux/app/ghostty/GhosttySessionsBottomSheetDialog.java` & `GhosttyMoreBottomSheetDialog.java` | Replace legacy left-edge swipe drawer (fixing Android back-gesture conflicts) and stock context menu. |
| **Unit tests** | `app/src/test/java/com/termux/app/ghostty/*Test.java`, `terminal-emulator/src/test/java/com/termux/terminal/Ghostty*Test.java`, `terminal-view/src/test/java/com/termux/view/GhosttyGlMathTest.java` | **139 JVM unit tests** across all 3 modules covering config parsing/writing, theme palette, fuzzy matching, profiles, key mapping, native ABI invariants, notifications, URL extraction, find matching, and GL math. |

## JNI Render Snapshot Contract

`GhosttyNative.nativeRenderUpdate` avoids per-frame object allocation by filling caller-owned primitive buffers:

- **`outMeta` (`int[]`, length ≥ `META_MIN_SIZE = 16 + 256`)**
  - `0..1`: `META_COLS`, `META_ROWS`
  - `2`: `META_DIRTY` (`0` = false, `1` = partial, `2` = full)
  - `3..8`: cursor visibility, `X`, `Y`, style (`BAR`/`BLOCK`/`UNDERLINE`/`BLOCK_HOLLOW`), blinking, wide tail
  - `9..11`: `META_DEFAULT_FG`, `META_DEFAULT_BG`, `META_CURSOR_COLOR` (ARGB)
  - `12..14`: `META_UTF8_BYTES_USED`, `META_IMAGE_COUNT`, `META_IMAGE_PIXELS_USED`
  - `16..271`: 256-entry palette (`META_PALETTE_OFFSET = 16`)
- **`outCells` (`int[]`, `CELL_STRIDE = 5` per cell)**
  - `[codepoint, fg, bg, flags, utf8Info]`
  - `flags` packs style bits (`BOLD`, `ITALIC`, `FAINT`, `BLINK`, `INVERSE`, `INVISIBLE`, `STRIKETHROUGH`, `OVERLINE`), 3-bit underline style (`shift 8`), 2-bit width (`NARROW`/`WIDE`/`SPACER_TAIL`/`SPACER_HEAD`, `shift 16`), and `SELECTED` (`bit 18`).
- **`outUtf8` (`byte[]`, 64 KiB initial buffer)** — grapheme cluster UTF-8 bytes referenced by `CELL_UTF8_INFO`.
- **`outImagesMeta` (`int[]`, `IMAGE_META_STRIDE = 14`) & `outImagePixels` (`byte[]`, 4 MiB initial buffer)** — Kitty graphics placements and RGBA8888 pixel payloads (64 MiB native storage limit configured in `GhosttyTerminalBackend` constructor, `allowFile = false`).

## Synchronous Native Callbacks

Invoked from native code during `nativeVtWrite` via `GhosttyNative.Callback`:
- `onWritePty(byte[] data)` — terminal query responses written back to PTY
- `onTitleChanged(String title)` — OSC title updates
- `onBell()` — bell events
- `onClipboardWrite(int location, String mime, byte[] data)` — OSC 52 clipboard writes (`STANDARD`, `SELECTION`, `PRIMARY`)
- `onPwdChanged(String pwd)` — working directory updates (OSC 7)

If a callback runs on a thread not attached to the JVM, `ghostty_jni.cpp` attaches and detaches automatically via `get_env` / `release_env`.

## Clone Package Compatibility Layer

Building with `-PtermuxPackageName=<custom.id>` lets Ghostty install alongside stock Termux (`com.termux`). Key adaptations:

- **`app/build.gradle` & `termux-shared/build.gradle`**: Expose `termuxPackageName` as `applicationId`, `manifestPlaceholders.TERMUX_PACKAGE_NAME`, and `BuildConfig.TERMUX_PACKAGE_NAME` (app display name set to `"Ghostty"`).
- **`TermuxShellEnvironment.java`**: When `TERMUX_PACKAGE_NAME != "com.termux"`, sets `LD_LIBRARY_PATH` to `TERMUX_LIB_PREFIX_DIR_PATH` (because stock binaries' `DT_RUNPATH` hardcodes `/data/data/com.termux`), sets `TERMINFO` and `TERMINFO_DIRS` to `TERMUX_PREFIX_DIR_PATH/share/terminfo` (fixing `clear` / `ncurses`), plus `APT_CONFIG`, `PS1`, and `HISTCONTROL`.
- **`TermuxSession.java`**: Ensures `workingDirectory` exists, bypasses stock `login` binary (which hardcodes `/data/data/com.termux/files/usr`), and launches `bash --norc -i` to avoid `Permission denied` on the compiled-in `SYS_BASHRC`.

## Native & App Build Pipeline

- **Supported ABIs**: `arm64-v8a` and `x86_64` only (`minSdkVersion 24`, `compileSdkVersion 36`, `targetSdkVersion 28`, `ndkVersion 27.3.13750724`).
- **Prebuilt `libghostty-vt.a`**: Built via `ghostty-vt-android/build_libghostty_vt.sh` using Zig `0.17.0` (`-Demit-lib-vt -Dcpu=baseline -Doptimize=ReleaseFast`) and NDK `27.3.13750724`.
- **Android APK build**: Uses Gradle + CMake (`terminal-emulator/src/main/cpp/CMakeLists.txt`). Split APKs enabled for `arm64-v8a` and `x86_64` (`universalApk false`).
- **Buildkite CI**: Pipeline `batuhantrkgl/ghostty-termux` (`.buildkite/pipeline.yml` + `tools/ci_build.sh`) clones `termux/termux-app` at `BASE_COMMIT.txt`, applies `ghostty-termux.patch` and `untracked/`, runs `:terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest` and `:app:assembleDebug` (or `:app:assembleRelease` when `RELEASE_BUILD=1`) inside `ghcr.io/cirruslabs/android-sdk:35`, and uploads `dist/*.apk`.

## Performance Characteristics (Measured On-Device)

After replacing per-frame `String` snapshots with lazy `System.arraycopy` snapshots in `GhosttyTerminalBackend`, coalescing background rects + run-batching `char[]` `drawText` in `GhosttyCanvasRenderer`, and pacing `TerminalSession.notifyScreenUpdate()` to `16 ms` (`~60 Hz`):

| Metric | Baseline (Build #12) | Build #13 (Batching) | Build #15 (+16 ms Pacing) |
|---|---|---|---|
| Frame time (p50 / p90 / p95) | `38 / 69 / 113 ms` | `15 / 25 / 53 ms` | **`15 / 22 / 36 ms`** |
| Janky frames (legacy) | `53.94%` (`55.47%`) | `41.51%` (`32.08%`) | **`28.63%` (`24.19%`)** |
| Slow issue draw commands | `861 / 2,158` | `1 / 212` | **`4 / 248`** |
| CPU (`com.termux`) | `62.0%` | `24.1%` | **`24.1%`** |
| TOTAL PSS RAM | `99.4 MB` | `73.2 MB` | **`71.5 MB`** |
