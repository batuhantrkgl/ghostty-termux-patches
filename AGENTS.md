# Agent Guide (`ghostty-termux`)

Instructions for AI coding agents working in this repository. Read [ARCHITECTURE.md](ARCHITECTURE.md), [DESIGN.md](DESIGN.md), and [RULES.md](RULES.md) before making non-trivial changes.

## Repository Context

- **Base repo**: `origin` points to upstream `https://github.com/termux/termux-app.git` at base commit `29e2f15`. **Do not push directly to `origin`.**
- **Patch & overlay repo**: Public repo `batuhantrkgl/ghostty-termux-patches` stores:
  - `BASE_COMMIT.txt` (upstream commit hash)
  - `ghostty-termux.patch` (`git diff --binary`)
  - `untracked/` (all new Ghostty files including `terminal-emulator/src/main/cpp/`)
  - `build_libghostty_vt.sh` (from `~/ghostty-vt-android/`)
- **Companion script**: `~/ghostty-vt-android/build_libghostty_vt.sh` rebuilds `libghostty-vt.a` using Zig `0.17.0` and NDK `27.3.13750724`.

## Files Owned by the Ghostty Overlay

### New / Untracked Files
- `terminal-emulator/src/main/cpp/CMakeLists.txt`
- `terminal-emulator/src/main/cpp/ghostty_jni.cpp`
- `terminal-emulator/src/main/cpp/third_party/ghostty-vt/{arm64-v8a,armeabi-v7a,x86_64}/`
- `terminal-emulator/src/main/java/com/termux/terminal/GhosttyNative.java`
- `terminal-emulator/src/main/java/com/termux/terminal/GhosttyTerminalBackend.java`
- `terminal-emulator/src/main/java/com/termux/terminal/GhosttyKeyMapper.java`
- `terminal-view/src/main/java/com/termux/view/ITerminalRenderer.java`
- `terminal-view/src/main/java/com/termux/view/GhosttyCanvasRenderer.java`
- `app/src/main/cpp/dpkg_ghostty.c`
- `app/src/main/cpp/ghostty_api.c`
- `app/src/main/cpp/ghostty_compat.c`
- `app/src/main/java/com/termux/app/ghostty/GhosttyApiProtocol.java`
- `app/src/main/java/com/termux/app/ghostty/GhosttyApiSocketServer.java`
- `app/src/main/java/com/termux/app/ghostty/GhosttyBootRunner.java`
- `app/src/main/java/com/termux/app/ghostty/GhosttyConfig.java`
- `app/src/main/java/com/termux/app/ghostty/GhosttyConfigWriter.java`
- `app/src/main/java/com/termux/app/ghostty/GhosttyNotificationHelper.java`
- `app/src/main/java/com/termux/app/ghostty/GhosttySettingsBottomSheetDialog.java`
- `app/src/main/java/com/termux/app/ghostty/GhosttyShortcutWidgetProvider.java`
- `app/src/main/java/com/termux/app/BootstrapBottomSheetDialog.java`
- `app/src/main/res/layout/dialog_ghostty_settings_bottom_sheet.xml`
- `app/src/main/res/layout/widget_ghostty_shortcuts.xml`
- `app/src/main/res/xml/ghostty_shortcut_widget_info.xml`
- `app/src/test/java/com/termux/app/GhosttyClonePathTest.java`
- `app/src/test/java/com/termux/app/ghostty/{GhosttyApiProtocolTest,GhosttyCompanionFeaturesTest,GhosttyConfigTest,GhosttyConfigExtendedTest,GhosttyConfigWriterTest,GhosttyNotificationHelperTest}.java`
- `terminal-emulator/src/test/java/com/termux/terminal/{GhosttyKeyMapperTest,GhosttyNativeAndBackendTest,GhosttyUrlAndScrollbarTest}.java`
- `.buildkite/pipeline.yml`, `tools/ci_build.sh`, `tools/test_dpkg_ghostty.sh`, `tools/test_ghostty_compat.sh`, `tools/test_ghostty_api.sh`
- `app/src/main/assets/ghostty/themes/*`
- `app/src/main/res/layout/dialog_bootstrap_bottom_sheet.xml`
- `app/src/main/res/drawable/{bg_*,ic_tabler_*}.xml`
- `app/src/main/res/drawable-nodpi/ic_launcher_foreground.png`
- `app/src/test/java/com/termux/app/ghostty/GhosttyConfigTest.java`

### Upstream Files Modified
- `gradle.properties`, `app/build.gradle`, `terminal-emulator/build.gradle`, `termux-shared/build.gradle`
- `app/src/main/res/values/strings.xml`, `app/src/main/res/layout/activity_termux.xml`, launcher mipmaps/icons
- `app/src/main/AndroidManifest.xml`, `app/src/main/java/com/termux/app/TermuxActivity.java`, `app/src/main/java/com/termux/app/TermuxApplication.java`, `app/src/main/java/com/termux/app/event/SystemEventReceiver.java`
- `app/src/main/java/com/termux/app/TermuxInstaller.java`
- `app/src/main/java/com/termux/app/terminal/TermuxTerminalSessionActivityClient.java`
- `app/src/main/java/com/termux/app/terminal/TermuxTerminalViewClient.java`
- `terminal-emulator/src/main/java/com/termux/terminal/TerminalSession.java`
- `terminal-view/src/main/java/com/termux/view/TerminalRenderer.java`
- `terminal-view/src/main/java/com/termux/view/TerminalView.java`
- `termux-shared/src/main/java/com/termux/shared/shell/am/AmSocketServer.java`
- `termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java`
- `termux-shared/src/main/java/com/termux/shared/termux/shell/TermuxShellUtils.java`
- `termux-shared/src/main/java/com/termux/shared/termux/shell/command/environment/TermuxShellEnvironment.java`
- `termux-shared/src/main/java/com/termux/shared/termux/shell/command/runner/terminal/TermuxSession.java`

## Environment & Build Caveats

- **ARM64 Termux host**: If running directly on Android/Termux, check installed tools first (`java`, `gradle`, `cmake`, `ninja`, `zig`, `ANDROID_HOME`). The x86_64 Linux Zig `0.17.0` and NDK `27.3.13750724` toolchains will **not** execute natively on ARM64.
- **Prebuilt / CI native libs**: CI builds `libghostty-vt.a` from source for `arm64-v8a`, `armeabi-v7a`, and `x86_64` via `tools/build_libghostty_vt_ci.sh` (`BUILD_LIBGHOSTTY_VT=1` by default). Keep all 3 ABIs in parity.
- **Target API constraints**: `minSdkVersion 24`, `targetSdkVersion 28`, `compileSdkVersion 36`, `ndkVersion 27.3.13750724`.

## Standard Verification Commands (on an Android SDK host)

```sh
# C compatibility & API IPC test suites
bash tools/test_dpkg_ghostty.sh
bash tools/test_ghostty_compat.sh
bash tools/test_ghostty_api.sh

# JVM unit tests (193 Ghostty tests across all 3 modules)
./gradlew :terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest

# Debug APK build (split ABIs: arm64-v8a, armeabi-v7a, x86_64)
./gradlew :app:assembleDebug

# Clone package build alongside stock Termux
./gradlew :app:assembleDebug -PtermuxPackageName=com.batuhantrkgl.ghostty
```

## Updating the Patch Backup

When exporting changes back to `batuhantrkgl/ghostty-termux-patches`:
1. Save `git rev-parse HEAD > BASE_COMMIT.txt`.
2. Export `git diff --binary > ghostty-termux.patch` (exclude temporary/doc artifacts only if unwanted).
3. Sync `git ls-files --others --exclude-standard` into `untracked/` preserving relative paths.
4. Commit and push to `batuhantrkgl/ghostty-termux-patches`.
