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
| **Native VT core** | `terminal-emulator/src/main/cpp/third_party/ghostty-vt/<abi>/lib/libghostty-vt.a` | Ghostty VT static libraries built from source in CI via Zig + NDK (`arm64-v8a`, `armeabi-v7a`, `x86_64`) and C headers (`include/ghostty/vt*.h`). |
| **JNI bridge** | `terminal-emulator/src/main/cpp/ghostty_jni.cpp` | Wraps `GhosttyTerminal`, `GhosttyRenderState`, row/cell/image iterators, `GhosttyKeyEncoder`, and `GhosttyKeyEvent`. |
| **CMake build** | `terminal-emulator/src/main/cpp/CMakeLists.txt` | Builds `libtermux.so` (legacy `../jni/termux.c`, 16 KB page-size aligned) and `libtermux-ghostty.so` (`ghostty_jni.cpp` + imported `ghostty-vt`). |
| **Java JNI bindings** | `terminal-emulator/src/main/java/com/termux/terminal/GhosttyNative.java` | Loads `termux-ghostty`, defines `Callback` and ABI constants (`META_*`, `CELL_*`, `IMAGE_META_*`, `STYLE_*`, `MOD_*`, `MOUSE_*`). |
| **Managed session backend** | `terminal-emulator/src/main/java/com/termux/terminal/GhosttyTerminalBackend.java` | Thread-safe (`synchronized`) wrapper per session. Safely probes `isAvailable()` so JVM unit tests work without `libtermux-ghostty.so`. |
| **Key encoding** | `terminal-emulator/src/main/java/com/termux/terminal/GhosttyKeyMapper.java` | Translates Android `KeyEvent` keycodes & modifiers into `GhosttyKey` enum values and calls `encodeKey`. |
| **Renderer interface** | `terminal-view/src/main/java/com/termux/view/ITerminalRenderer.java` | Surface abstraction (`Canvas` now; future GLES/Vulkan backend). |
| **Canvas renderer** | `terminal-view/src/main/java/com/termux/view/GhosttyCanvasRenderer.java` | Zero-alloc `char[]` run-batched `Canvas` renderer with coalesced background rects, cached paint state, full RGB/palette colors, text styles, wide/grapheme cells, cursor, selection, and Kitty graphics RGBA8888 placements. |
| **GL renderer foundation** | `terminal-view/src/main/java/com/termux/view/GhosttyGlRenderer.java` & `GhosttyGlMath.java` | Optional OpenGL ES `GLSurfaceView.Renderer` foundation with GLES 2.0-compatible shaders, frame texture compositing, CRT scanline & phosphor glow uniforms, and pure-Java math/vertex helpers. |
| **Config & themes** | `app/src/main/java/com/termux/app/ghostty/GhosttyConfig.java` | Parses `~/.config/ghostty/config`, resolves theme files (user themes dir first, then `assets/ghostty/themes/`), and loads `~/.termux/colors.properties` as a base color layer. |
| **Onboarding UI** | `app/src/main/java/com/termux/app/BootstrapBottomSheetDialog.java` | 2-page `BottomSheetDialog` for bootstrap installation (Page 1) and optional `pkg` update (Page 2) with live monospace logs. |
| **Settings & Theme UI** | `app/src/main/java/com/termux/app/ghostty/GhosttySettingsBottomSheetDialog.java` & `GhosttyConfigWriter.java` | Live bottom-sheet settings & theme picker that updates `~/.config/ghostty/config` in place (preserving comments/unknown keys) and triggers live reload. |
| **Notifications** | `app/src/main/java/com/termux/app/ghostty/GhosttyNotificationHelper.java` | Manages `"Ghostty Sessions"` (`InboxStyle`, Wake Lock / New Session / Exit) and `"Ghostty Alerts"` (throttled bell & background exit alerts). |
| **Theme & sheet chrome** | `app/src/main/java/com/termux/app/ghostty/GhosttyThemePalette.java` & `GhosttySheetStyle.java` | Derives UI chrome colors from active `GhosttyConfig` (dark & light themes), applies transparent `Theme.Ghostty.BottomSheetDialog`, strips Material halos, clips 24dp top corners, and runs M3 entrance animations. |
| **Command Palette & Profiles** | `app/src/main/java/com/termux/app/ghostty/GhosttyCommandPaletteDialog.java`, `GhosttyFuzzyMatcher.java`, `GhosttyProfiles.java` | Fuzzy search across actions, themes, sessions, and tab-delimited SSH/quick-command profiles (`~/.config/ghostty/profiles.conf`). |
| **In-terminal Find** | `app/src/main/java/com/termux/app/ghostty/GhosttyFindDialog.java` | Case-insensitive grid search with match stepping (`↑`/`↓`) and 1-tap line copy backed by `GhosttyTerminalBackend.findMatches(...)`. |
| **Sessions & More sheets** | `app/src/main/java/com/termux/app/ghostty/GhosttySessionsBottomSheetDialog.java` & `GhosttyMoreBottomSheetDialog.java` | Replace legacy left-edge swipe drawer (fixing Android back-gesture conflicts) and stock context menu. |
| **Built-in `Termux:API` IPC** | `app/src/main/cpp/ghostty_api.c`, `app/src/main/java/com/termux/app/ghostty/GhosttyApi{Protocol,SocketServer}.java` | Native PIE client (`libghostty-api.so`) and abstract `LocalServerSocket` (`@<pkg>.api`, `SO_PEERCRED` UID verified) powering `$PREFIX/bin/termux-*` shims (`clipboard-get`/`set`, `toast`, `vibrate`, `notification`, `notification-remove`, `battery-status`, `volume`, `brightness`, `open-url`, `share`, `api-status`). |
| **Built-in `Termux:Boot` & `Widget`** | `app/src/main/java/com/termux/app/ghostty/GhosttyBootRunner.java`, `GhosttyShortcutWidgetProvider.java` | Opt-in boot script runner (`~/.termux/boot/*`) invoked by `SystemEventReceiver`, plus home-screen AppWidget launching up to 5 executable scripts from `~/.shortcuts/` (foreground) and `~/.shortcuts/tasks/` (background) via `RunCommandService`. |
| **Clone compatibility shim** | `app/src/main/cpp/ghostty_compat.c` | `LD_PRELOAD` library (`libghostty-compat.so`, linked with `-Wl,--exclude-libs,ALL` to avoid leaking `compiler-rt`/`__emutls`) redirecting hardcoded `/data/data/com.termux` paths, relative `dirfd` lookups, `AF_UNIX` sockets, `dlopen`, `exec*`/`posix_spawn`, missing Unix shebangs (`#!/usr/bin/env`), `sshd`/`sshd-session` child env restoration, Thumb-2-safe `direct_syscall()` (`__arm__`/`r7`), automatic `proot` wrapping for static Linux ELFs (with relocated `PROOT_*` env vars, synthesized `/etc/passwd`, and `/dev/shm` bind mount), and generic `syscall()` (`statx`/`openat`/etc.) without poisoning `vfork()` parent state. |
| **Clone `dpkg` replacement** | `app/src/main/cpp/dpkg_ghostty.c` | Zero-server C `dpkg` (`libdpkg-ghostty.so`) that unpacks Termux `.deb`s into `$PREFIX`, rewrites text/JS files up to 32 MiB (full-buffer NUL check) and `--relocate-text [dir]`, and rewrites ELF `DT_RUNPATH`/`DT_RPATH` to `$ORIGIN`-relative paths during unpack and via `--patch-runpath [dir]`. |
| **Unit & C tests** | `app/src/test/java/com/termux/app/GhosttyClonePathTest.java`, `app/src/test/java/com/termux/app/ghostty/*Test.java`, `terminal-emulator/src/test/java/com/termux/terminal/Ghostty*Test.java`, `terminal-view/src/test/java/com/termux/view/GhosttyGlMathTest.java`, `tools/test_{dpkg_ghostty,ghostty_compat,ghostty_api}.sh` | **193 JVM unit tests** across all 3 modules plus **18 `dpkg-ghostty` C tests**, **10 `ghostty-compat` `LD_PRELOAD` test groups** (incl. `coreutils mkdir -p + cp`, Unix shebang fallback, and static ELF auto-`proot`), and the **`ghostty-api` C IPC test suite**. |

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

Building with `-PtermuxPackageName=<custom.id>` (release default: `com.batuhantrkgl.ghostty`) lets Ghostty install alongside stock Termux (`com.termux`) while remaining compatible with standard Termux packages and commands:

- **`app/build.gradle` & `termux-shared/build.gradle`**: Expose `termuxPackageName` as `applicationId`, `manifestPlaceholders.TERMUX_PACKAGE_NAME`, and `BuildConfig.TERMUX_PACKAGE_NAME` (app display name set to `"Ghostty"`).
- **`libghostty-compat.so` (`app/src/main/cpp/ghostty_compat.c`)**: `LD_PRELOAD` shim translating `/data/data/com.termux` references across libc file/dir/stat/link/temp/chdir/`AF_UNIX`/`dlopen`/`exec*`/`posix_spawn` APIs, including relative `dirfd` resolution (e.g. `coreutils mkdir -p`), inline `direct_syscall()` (Thumb-2 `r7`-safe on `armeabi-v7a`) so `vfork()` children never corrupt parent TLS state, generic `syscall()` interception (e.g. Bun/Zig `SYS_statx` with `(uint32_t)AT_FDCWD`), missing Unix shebang mapping (`#!/usr/bin/env` → `$PREFIX/bin/env`), `sshd`/`sshd-session` child environment restoration (`LD_PRELOAD`, `GHOSTTY_COMPAT_SO`, `HOME`), `-Wl,--exclude-libs,ALL` to prevent leaked `compiler-rt`/`__emutls` exports breaking Node.js TLS, and automatic `proot` wrapping for static Linux ELFs (setting `PROOT_TMP_DIR`, `PROOT_LOADER`, `PROOT_LOADER_32`, `GHOSTTY_IN_PROOT=1`, binding `resolv.conf`/`cert.pem`, synthesizing `/etc/passwd`, and binding `/dev/shm`; opt out with `GHOSTTY_NO_AUTO_PROOT=1`).
- **`libghostty-api.so` (`app/src/main/cpp/ghostty_api.c`) & `GhosttyApiSocketServer`**: Built-in abstract Unix socket IPC server (`@<pkg>.api`, kernel `SO_PEERCRED` UID verified) powering thin `$PREFIX/bin/termux-*` shims without requiring a separate `Termux:API` APK or matching `sharedUserId`.
- **`TermuxConstants.java` & `TermuxActivity.java`**: When `TERMUX_PACKAGE_NAME != "com.termux"`, `TERMUX_*_FDROID_PACKAGE_URL` constants point to Ghostty GitHub Releases instead of non-existent F-Droid pages, and `showStylingDialog()` falls back directly to `GhosttySettingsBottomSheetDialog`.
- **`dpkg-ghostty` (`app/src/main/cpp/dpkg_ghostty.c`)**: Zero-server C `dpkg` replacement shipped as `libdpkg-ghostty.so`:
  - Rewrites hardcoded `com.termux` paths in symlinks and NUL-free text/script/JS bundles up to **32 MiB** (full-buffer NUL check prevents corrupting binaries with ASCII headers).
  - Rewrites ELF `DT_RUNPATH`/`DT_RPATH` entries in-place inside `.dynstr` to `$ORIGIN`-relative paths (deduplicates repeated tokens, supports `$PREFIX/lib/<subdir>`, guards against `.dynstr` suffix-aliasing, and handles `ETXTBSY`/hardlinks via temp copy + atomic `rename`).
  - Exposes `--patch-runpath [dir]` and `--relocate-text [dir]` so existing installs migrate cleanly without wiping data (skipping already-relocated destination prefixes for idempotency).
- **`TermuxShellEnvironment.java`**: Exports `SHELL`, `TERMUX__PREFIX`, `TERMUX__HOME`, `LD_PRELOAD`/`GHOSTTY_COMPAT_SO`, `APT_CONFIG`, TLS/terminfo/`VIMRUNTIME`/`TMUX_TMPDIR`/`GIT_*`/`PKG_CONFIG_PATH` overrides. Once `etc/.ghostty-runpath-v1` exists, leaves **`LD_LIBRARY_PATH` unset** (matching stock Termux) so Termux's OpenSSL 4 `libcrypto.so` never hijacks Android system libraries (e.g. `/system/lib64/libsqlite.so` in `fastfetch`).
- **`TermuxInstaller.java`**: Writes `apt.conf`, symlinks `etc/termux/chosen_mirrors` → `mirrors/default` on fresh installs when missing, installs the `bin/am` shim (rewriting main-app targets through `termux-am-socket`), installs/refreshes built-in `$PREFIX/bin/termux-*` API shims backed by `libghostty-api.so` (never overwriting user-installed `termux-api` binaries), patches `bin/login` to preserve `GHOSTTY_COMPAT_SO`, and runs one-shot `--patch-runpath` (`etc/.ghostty-runpath-v1`) and `--relocate-text` (`etc/.ghostty-text-reloc-v1`) migrations on launch.
- **`TermuxSession.java`**: Launches `bash -i` when `libghostty-compat.so` is present (allowing normal bashrc/profile loading) and falls back to `bash --norc -i` otherwise.

## Native & App Build Pipeline

- **Supported ABIs**: `arm64-v8a`, `armeabi-v7a`, and `x86_64` (`minSdkVersion 24`, `compileSdkVersion 36`, `targetSdkVersion 28`, `ndkVersion 27.3.13750724`).
- **`libghostty-vt.a`**: Built from source in CI (`BUILD_LIBGHOSTTY_VT=1` default) via `tools/build_libghostty_vt_ci.sh` using Zig `0.17.0` (`-Demit-lib-vt -Dcpu=baseline -Doptimize=ReleaseFast`) and NDK `27.3.13750724`.
- **Android APK build**: Uses Gradle + CMake (`terminal-emulator/src/main/cpp/CMakeLists.txt`). Split APKs enabled for `arm64-v8a`, `armeabi-v7a`, and `x86_64` (`universalApk false`).
- **Buildkite CI**: Pipeline `batuhantrkgl/ghostty-termux` (`.buildkite/pipeline.yml` + `tools/ci_build.sh`) clones `termux/termux-app` at `BASE_COMMIT.txt`, applies `ghostty-termux.patch` and `untracked/`, builds `libghostty-vt.a` for all 3 ABIs, compiles `libdpkg-ghostty.so`/`libghostty-api.so`/`libghostty-compat.so`, runs NDK/ELF/16 KB page-size/no-leaked-`emutls` checks, runs `tools/test_dpkg_ghostty.sh`, `tools/test_ghostty_compat.sh`, and `tools/test_ghostty_api.sh`, runs `:terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest`, and builds `:app:assembleDebug` (or signed `:app:assembleRelease` when `RELEASE_BUILD=1`) inside `ghcr.io/cirruslabs/android-sdk:35`, publishing `dist/*.apk` + `SHA256SUMS.txt`.

## Performance Characteristics (Measured On-Device)

After replacing per-frame `String` snapshots with lazy `System.arraycopy` snapshots in `GhosttyTerminalBackend`, coalescing background rects + run-batching `char[]` `drawText` in `GhosttyCanvasRenderer`, and pacing `TerminalSession.notifyScreenUpdate()` to `16 ms` (`~60 Hz`):

| Metric | Baseline (Build #12) | Build #13 (Batching) | Build #15 (+16 ms Pacing) |
|---|---|---|---|
| Frame time (p50 / p90 / p95) | `38 / 69 / 113 ms` | `15 / 25 / 53 ms` | **`15 / 22 / 36 ms`** |
| Janky frames (legacy) | `53.94%` (`55.47%`) | `41.51%` (`32.08%`) | **`28.63%` (`24.19%`)** |
| Slow issue draw commands | `861 / 2,158` | `1 / 212` | **`4 / 248`** |
| CPU (`com.termux`) | `62.0%` | `24.1%` | **`24.1%`** |
| TOTAL PSS RAM | `99.4 MB` | `73.2 MB` | **`71.5 MB`** |
