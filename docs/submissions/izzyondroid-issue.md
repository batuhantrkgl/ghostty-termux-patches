<!-- Submit at: https://codeberg.org/IzzyOnDroid/repodata/issues/new/choose (App Inclusion Request) -->
**Title:** `[AppRequest] Ghostty for Android`
**Labels:** `app-request`, `needs/llm-check`

### Guidelines
- [x] I am the developer of the app.
- [x] The app complies with the [App Inclusion Policy](https://izzyondroid.org/docs/general/AppInclusionPolicy/).
- [x] The app is not already listed in the repo or issue tracker.
- [x] The [Fastlane](https://izzyondroid.org/docs/general/Fastlane/) folder is available in the app's repo.

---
### App meta-data

### Link to the source code
https://github.com/batuhantrkgl/ghostty-termux-patches

### Link to app in another app store
F-Droid RFP: https://gitlab.com/fdroid/rfp/-/work_items/5217

### License used
GPL-3.0-only (with `libghostty-vt` under MIT)

### Categories
- Development
- System

### Summary
Termux-compatible terminal powered by `libghostty-vt` with Kitty graphics, live themes, built-in core `Termux:API` IPC shims, boot scripts, and home-screen shortcuts.

### Description
`ghostty-termux` embeds Ghostty's native `libghostty-vt` VT engine inside Termux's PTY and package environment, using a unique package ID (`com.batuhantrkgl.ghostty`) so it installs side-by-side with stock Termux (`com.termux`).

- Native `libghostty-vt` engine (24-bit truecolor, bold/italic/faint/inverse/invisible/underline/strikethrough/overline, wide & grapheme cells, Kitty keyboard protocol)
- Kitty graphics protocol inline RGBA8888 rendering (64 MiB capped storage, local file loading disabled)
- Live `~/.config/ghostty/config` editor, 8 bundled themes, `~/.termux/colors.properties` base layer, and font family picker
- Fuzzy Command Palette (`Ctrl+Alt+O`), SSH/quick-command profiles, in-terminal Find (`Ctrl+Alt+F`), gesture-friendly Sessions sheet, and flat borderless Extra Keys bar
- Built-in core `Termux:API` IPC commands (`clipboard`, `toast`, `vibrate`, `notification`, `battery-status`, `volume`, `brightness`, `open-url`, `share`), opt-in `~/.termux/boot/` runner, and `~/.shortcuts/` home-screen AppWidget
- Clone compatibility layer (`libghostty-compat.so`, `dpkg-ghostty`, automatic `proot` wrapper for static Linux ELFs, `termux-am-socket` shim)
- Split signed release APKs (`arm64-v8a`, `armeabi-v7a`, `x86_64`) with monotonic `versionCode` and semver `versionName` derived from release tags (latest: `v0.5.13`, `versionCode 5013`)
- Fastlane metadata and 4 real Android 16 phone screenshots under `fastlane/metadata/android/en-US/`

---
### Technical instructions

### Build instructions
CI pipeline: `.buildkite/pipeline.yml` + `tools/ci_build.sh` (Buildkite inside `ghcr.io/cirruslabs/android-sdk:35`, builds `libghostty-vt.a` from pinned Ghostty source via Zig `0.17.0` + NDK `27.3.13750724`).

```sh
git clone https://github.com/termux/termux-app.git ghostty-termux
cd ghostty-termux
git checkout "$(tr -d '[:space:]' < ../ghostty-termux-patches/BASE_COMMIT.txt)"
git apply ../ghostty-termux-patches/ghostty-termux.patch
cp -a ../ghostty-termux-patches/untracked/. .
BUILD_LIBGHOSTTY_VT=1 TERMUX_PACKAGE_NAME=com.batuhantrkgl.ghostty bash tools/ci_build.sh
```

---
### AI Tools Usage

### Assistance Level
Substantial – Used throughout development

### "AI" Tool(s)
Antigravity / Gemini coding agent

### What did the tools help with, and how?
Assisted with architecture, JNI/C shim implementation (`libghostty-compat.so`, `dpkg-ghostty`, `libghostty-api.so`), Android UI/BottomSheet work, automated C/JVM tests, debugging on real Android devices, and documentation.

### AI Accountability
- [x] The human developer(s) reviewed and edited all "AI"-generated outputs
- [x] The human developer(s) ran manual tests and manually verified all changes

### Further Notices
This repository is maintained as a reproducible patch + overlay on top of a pinned upstream `termux/termux-app` commit (`BASE_COMMIT.txt`). Signed per-ABI release APKs (`arm64-v8a`, `armeabi-v7a`, `x86_64`) plus `SHA256SUMS.txt` are published on GitHub Releases: https://github.com/batuhantrkgl/ghostty-termux-patches/releases
