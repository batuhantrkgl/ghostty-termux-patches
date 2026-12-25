# Engineering Rules (`ghostty-termux`)

These rules apply to all human and AI changes in `ghostty-termux`.

## 1. JNI ABI Synchronization
- Every constant shared between `terminal-emulator/src/main/java/com/termux/terminal/GhosttyNative.java` and `terminal-emulator/src/main/cpp/ghostty_jni.cpp` **must** match identically (`META_*`, `CELL_STRIDE`, `IMAGE_META_STRIDE`, `MOUSE_MODE_*`, `MOUSE_FORMAT_*`, `CURSOR_STYLE_*`, `KEY_ACTION_*`, `MOD_*`, `CLIPBOARD_*`).
- Never reorder or repurpose existing `outMeta` or `outImagesMeta` indices without updating both sides and `GhosttyCanvasRenderer.java` in the same change.
- Always check and clear pending JNI exceptions (`env->ExceptionCheck()` / `env->ExceptionClear()`) after invoking Java callbacks from native code, and detach threads attached by `get_env`.

## 2. Thread Safety & Lifecycle
- All native handle access in `GhosttyTerminalBackend` must remain `synchronized` and guarded against `mHandle == 0L`.
- Every native handle allocated via `nativeCreate` must be freed via `nativeDestroy` (no leaked `GhosttyTerminal`, `GhosttyRenderState`, or iterators).
- Keep `GhosttyTerminalBackend.isAvailable()` safe on JVM unit tests where `libtermux-ghostty.so` cannot be loaded (`UnsatisfiedLinkError` / `NoClassDefFoundError` must return `false`, never crash).

## 3. Native Build & ABI Rules
- Maintain parity between `arm64-v8a` and `x86_64` under `terminal-emulator/src/main/cpp/third_party/ghostty-vt/`.
- Keep `minSdkVersion 24` and `ndkVersion 27.3.13750724` aligned with the prebuilt `libghostty-vt.a` artifacts.
- Preserve `-Wl,-z,max-page-size=16384` in `CMakeLists.txt` for Android 15/16 16 KB page-size compatibility.
- Keep Kitty graphics file loading disabled (`allowFile = false`) and bounded by the configured storage limit (currently 64 MiB).

## 4. Rendering & Config Boundaries
- Render changes should target `ITerminalRenderer` / `GhosttyCanvasRenderer` so `TerminalView` stays backend-agnostic for future GLES/Vulkan work.
- Do not introduce per-cell Java object allocations inside `GhosttyCanvasRenderer.render(...)` hot loops; reuse caller-owned primitive buffers (`mMeta`, `mCells`, `mUtf8`, `mImagesMeta`, `mImagePixels`).
- Reject theme names containing `..`, `/`, or `\` in `GhosttyConfig.createDefaultThemeProvider`.
- When adding a new `GhosttyConfig` key, add unit test coverage in `app/src/test/java/com/termux/app/ghostty/GhosttyConfigTest.java` and update `DESIGN.md`.

## 5. Clone Package & Upstream Diff Hygiene
- Never assume the package name is `com.termux`. Gate Termux-clone workarounds on `!"com.termux".equals(TermuxConstants.TERMUX_PACKAGE_NAME)`.
- Keep `LD_LIBRARY_PATH` unset once `etc/.ghostty-runpath-v1` exists (`dpkg-ghostty` rewrites ELF `DT_RUNPATH`/`DT_RPATH` to `$ORIGIN`-relative paths); preserve `APT_CONFIG`, `TERMUX__PREFIX`, `TERMUX__HOME`, `LD_PRELOAD`/`GHOSTTY_COMPAT_SO`, and `termux-am-socket` `bin/am` routing.
- In `dpkg_ghostty.c`, keep the full-buffer NUL check on text relocation (currently capped at 32 MiB) so large JS bundles (e.g. `opencode`) are relocated without corrupting binary assets.
- In `ghostty_compat.c`, never touch `t_in_shim` or `dlsym` inside `syscall()`, `execve*`, `fexecve`, or `posix_spawn*` (use `direct_syscall()`); `vfork()` children share address space with the parent and would otherwise poison parent TLS state.
- Keep changes to upstream `termux/termux-app` files minimal and localized; prefer putting new Ghostty code in `ghostty/` or `Ghostty*.java` files to keep rebase/patch maintenance painless.
- **Never push** to upstream `origin` (`termux/termux-app.git`). Push overlay updates only to `batuhantrkgl/ghostty-termux-patches`.
