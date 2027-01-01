<div align="center">

# 👻 Ghostty for Android (`ghostty-termux`)

**A `libghostty-vt`-powered terminal emulator for Android**, built as a clean overlay on top of `termux/termux-app`.

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Build status](https://badge.buildkite.com/39d9cd5e777528030537c8c688f47257f70d375959e75632e2.svg?branch=main)](https://buildkite.com/batuhantrkgl/ghostty-termux)
[![Tests](https://img.shields.io/badge/tests-193%20JVM%20%2B%20C%20suites-brightgreen.svg)](https://buildkite.com/batuhantrkgl/ghostty-termux)
[![Android API](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-3DDC84.svg?logo=android&logoColor=white)](https://developer.android.com)
[![ABIs](https://img.shields.io/badge/ABIs-arm64--v8a%20%7C%20armeabi--v7a%20%7C%20x86__64-7AA2F7.svg)](#downloads--releases)
[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-support-FFDD00.svg?logo=buy-me-a-coffee&logoColor=black)](https://buymeacoffee.com/batuhantrkgl)
[![Obtainium](https://img.shields.io/badge/Get%20it%20on-Obtainium-8E44AD.svg?logo=android&logoColor=white)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/batuhantrkgl/ghostty-termux-patches)

</div>

---

## What is this?

`ghostty-termux` embeds the native **`libghostty-vt`** engine (compiled via Zig + Android NDK as a static library and exposed over JNI in `libtermux-ghostty.so`) inside Termux's proven PTY/package environment — then layers a modern, theme-adaptive Android UI on top.

This repo is a **lightweight patch & overlay** on top of upstream `termux/termux-app` (pinned at `BASE_COMMIT.txt`) so it stays easy to inspect, rebase, and rebuild in CI.

## Highlights

- **Native `libghostty-vt` Engine** — full 24-bit truecolor, bold/italic/faint/inverse/invisible/underline/strikethrough/**overline**, wide & grapheme cluster cells, and Kitty keyboard protocol encoding.
- **Kitty Graphics Protocol** — inline RGBA8888 images rendered via chunked APC `_G` (64 MiB capped storage, local file reads disabled for safety).
- **Zero-Alloc Run-Batched Rendering** — lazy `System.arraycopy` grid snapshots, coalesced background rects, `char[]` batched `drawText` calls, and `16 ms` (~60 Hz) frame-pacing coalescing.
- **Live Ghostty Config & 8 Bundled Themes** — parses `~/.config/ghostty/config`, merges user themes before bundled assets (`Catppuccin Mocha`, `Catppuccin Latte`, `Dracula`, `Gruvbox Dark`, `Nord`, `OneHalfDark`, `Solarized Dark`, `TokyoNight`), and edits keys in place without wiping comments.
- **Theme-Adaptive UI Chrome** — status bar, navigation bar, light/dark system icons, Extra Keys bar, and all BottomSheets dynamically adapt to both dark and light themes.
- **Fuzzy Command Palette & Saved Profiles** — `Ctrl+Alt+O` searches actions, open sessions, themes (1-tap live switch), and SSH/quick-command profiles (`~/.config/ghostty/profiles.conf`).
- **In-Terminal Find** — `Ctrl+Alt+F` searches the visible Ghostty grid with match counts, `↑`/`↓` stepping, and 1-tap line copy.
- **Flat Borderless Extra Keys Bar** — matches the active theme background seamlessly with zero two-tone contrast, rounded swipe-up popups, and balanced 8-key rows (`≡` Sessions, `KEYBOARD`).
- **Gesture-Friendly Sessions Sheet** — replaces the legacy left-edge swipe drawer (fixing Android back-gesture conflicts) with a clean BottomSheet featuring session cards, shortened `~/` cwd, close (`×`), and long-press rename.
- **Upgraded Dual-Channel Notifications** — `"Ghostty Sessions"` (`InboxStyle`, TokyoNight `#7AA2F7` accent, **Wake Lock / New Session / Exit** actions) and `"Ghostty Alerts"` (rate-limited bell + background exit alerts).
- **Clickable URLs & OSC Support** — single-tap `http://`/`https://` links, OSC 8 hyperlinks, OSC 52 clipboard writes, OSC 0 titles, OSC 7 cwd.
- **OpenGL ES Renderer Foundation** — `GhosttyGlRenderer` & `GhosttyGlMath` ready alongside `GhosttyCanvasRenderer` with optional CRT scanline & phosphor glow shader uniforms.
- **Built-in Companion Features (No Extra APKs)** — core `Termux:API` CLI commands (`clipboard-get`/`set`, `toast`, `vibrate`, `notification`, `notification-remove`, `battery-status`, `volume`, `brightness`, `open-url`, `share`, `api-status`) over an authenticated abstract Unix socket (`@com.batuhantrkgl.ghostty.api` + `libghostty-api.so`), opt-in `Termux:Boot` runner (`~/.termux/boot/`), home-screen `Termux:Widget` AppWidget (`~/.shortcuts/` & `~/.shortcuts/tasks/`), and `Termux:Styling` parity (font family picker + `~/.termux/colors.properties` base layer).
- **Static Linux ELF Auto-`proot` & SSH Compatibility** — automatically wraps static Linux ELFs (e.g. `CGO_ENABLED=0` Go binaries like `bk`) with `proot` when installed (`PROOT_TMP_DIR`/`PROOT_LOADER`/`PROOT_LOADER_32`, synthesized `/etc/passwd`, `/etc/resolv.conf`, `/etc/ssl/certs/ca-certificates.crt`, `/dev/shm`; opt out with `GHOSTTY_NO_AUTO_PROOT=1`), restores `LD_PRELOAD`/`GHOSTTY_COMPAT_SO`/`HOME` for `sshd`/`sshd-session` login shells, maps missing Unix shebangs (`#!/usr/bin/env`), and excludes leaked `compiler-rt`/`emutls` exports (`-Wl,--exclude-libs,ALL`).

## Comparison: Ghostty (`ghostty-termux`) vs Stock Termux

| Feature | Ghostty (`ghostty-termux`) | Stock Termux |
|---|---|---|
| **VT Engine** | `libghostty-vt` (Zig, native JNI) | Java `TerminalEmulator` |
| **Kitty Graphics Protocol** | ✅ Inline RGBA8888 (64 MiB cap) | ❌ Not supported |
| **Kitty Keyboard Protocol** | ✅ `GhosttyKeyMapper` + native encoder | ❌ Not supported |
| **Overline (`SGR 53`)** | ✅ Native | ❌ Not supported |
| **Config & Themes** | ✅ `~/.config/ghostty/config` + 8 built-in themes + live picker | Manual `colors.properties` |
| **Command Palette** | ✅ Fuzzy search (`Ctrl+Alt+O`) | ❌ |
| **SSH / Quick Profiles** | ✅ `~/.config/ghostty/profiles.conf` | ❌ |
| **In-Terminal Find** | ✅ Search sheet (`Ctrl+Alt+F`) | ❌ |
| **Left Drawer vs Back Gesture** | ✅ Locked closed, replaced by `≡` Sessions sheet | Conflicts with Android edge back gesture |
| **Context Menu ("More")** | ✅ Grouped dark Ghostty BottomSheet | Plain stock Android popup |
| **Extra Keys Bar** | ✅ Flat borderless, live theme-synced | Fixed dark flat buttons |
| **Notifications** | ✅ Dual channel, `InboxStyle`, New Session action, throttled bell alerts | Single line, 2 actions |
| **Clone Package Support** | ✅ Full side-by-side (`com.batuhantrkgl.ghostty`): `libghostty-compat.so` shim (shebang fallback, `sshd` env restore, static ELF auto-`proot`, `-Wl,--exclude-libs,ALL`), `dpkg-ghostty` (`$ORIGIN` `DT_RUNPATH` + 32 MiB text relocation), `termux-am-socket` `am` shim, default mirror symlink, no global `LD_LIBRARY_PATH` | Hardcoded `/data/data/com.termux` |
| **Built-in Companion Features** | ✅ Core `Termux:API` IPC (`libghostty-api.so`), opt-in `Boot` (`~/.termux/boot/`), `Widget` (`~/.shortcuts/`), Font Family picker + `colors.properties` | Requires separate add-on APKs |
| **ABIs** | `arm64-v8a`, `armeabi-v7a`, `x86_64` | `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` |
| **Automated Tests** | **193 Ghostty JVM tests** + **18 `dpkg-ghostty` C tests** + **10+ `ghostty-compat` test groups** + **`ghostty-api` C IPC test** | Upstream tests only |

## Measured On-Device Performance

Measured live via `dumpsys gfxinfo`, `dumpsys meminfo`, and `top` on Android (ARM64):

| Metric | Build #12 (Baseline) | Build #13 (Zero-Alloc + Batching) | Build #15 (+16 ms Frame Pacing) | Total Improvement |
|---|---|---|---|---|
| **Frame time (p50)** | `38 ms` | `15 ms` | **`15 ms`** | **2.5× faster** |
| **Frame time (p90)** | `69 ms` | `25 ms` | **`22 ms`** | **3.1× faster** |
| **Frame time (p95)** | `113 ms` | `53 ms` | **`36 ms`** | **3.1× faster** |
| **Janky frames** | `53.94%` | `41.51%` | **`28.63%`** | **~1.9× lower** |
| **Slow draw commands** | `861 / 2,158` | `1 / 212` | **`4 / 248`** | **~25× lower** |
| **Slow bitmap uploads** | `6` | `0` | **`0`** | **Eliminated** |
| **CPU (`com.termux`)** | `62.0%` | `24.1%` | **`24.1%`** | **2.6× lower** |
| **TOTAL PSS RAM** | `99.4 MB` | `73.2 MB` | **`71.5 MB`** | **−28%** |
| **Java Heap** | `16.2 MB` | `12.1 MB` | **`9.7 MB`** | **−40%** |
| **Native Heap** | `30.0 MB` | `16.6 MB` | **`14.6 MB`** | **−51%** |

## Downloads & Releases

| Channel | Status | Notes |
|---|---|---|
| **GitHub Releases** | ✅ Live | [Latest release](https://github.com/batuhantrkgl/ghostty-termux-patches/releases/latest) — signed side-by-side `com.batuhantrkgl.ghostty` APKs (`arm64-v8a`, `armeabi-v7a`, & `x86_64`) + `SHA256SUMS.txt` |
| **F-Droid Repo (Self-Hosted)** | ✅ Live | [Repo page & 1-tap add](https://batuhantrkgl.github.io/ghostty-termux-patches/) — works in **F-Droid**, **Droid-ify**, & **Neo Store** (auto-updated by Buildkite CI) |
| **Obtainium** | ✅ Live | [1-tap add to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/batuhantrkgl/ghostty-termux-patches) for automatic release updates |
| **IzzyOnDroid** | Declined | [#1310](https://codeberg.org/IzzyOnDroid/repodata/issues/1310) declined under IzzyOnDroid's AI Policy — use our self-hosted F-Droid repo above instead |
| **F-Droid** | RFP Open | [Request for Packaging #5217](https://gitlab.com/fdroid/rfp/-/work_items/5217) on GitLab |
| **Awesome-Termux** | PR Open | [T4P4N/Awesome-Termux #18](https://github.com/T4P4N/Awesome-Termux/pull/18) |

Tagged releases (`v*`) are built by **Buildkite** inside `ghcr.io/cirruslabs/android-sdk:35` and published to [GitHub Releases](https://github.com/batuhantrkgl/ghostty-termux-patches/releases).

> **Side-by-side install:** Releases are signed with package ID **`com.batuhantrkgl.ghostty`**, so Ghostty installs alongside stock Termux (`com.termux`) without conflicts. Upgrading between `v0.5.x` releases requires no data wipe — launch migrations run automatically. You can also build with a custom ID via `-PtermuxPackageName=<id>`. See [DISTRIBUTION.md](DISTRIBUTION.md).

## Screenshots

| Terminal & Built-in `Termux:API` | Ghostty Settings | Command Palette | Sessions Sheet |
| :---: | :---: | :---: | :---: |
| ![Terminal](docs/screenshots/terminal.png) | ![Settings](docs/screenshots/settings-sheet.png) | ![Command Palette](docs/screenshots/command-palette.png) | ![Sessions](docs/screenshots/sessions-sheet.png) |

## Restore & Build From Source

```sh
git clone https://github.com/termux/termux-app.git ghostty-termux
cd ghostty-termux
git checkout "$(cat ../ghostty-termux-patches/BASE_COMMIT.txt)"
git apply ../ghostty-termux-patches/ghostty-termux.patch
cp -a ../ghostty-termux-patches/untracked/. .

# Run C compatibility & API IPC test suites
bash tools/test_dpkg_ghostty.sh
bash tools/test_ghostty_compat.sh
bash tools/test_ghostty_api.sh

# Run all 193 Ghostty unit tests across all 3 modules
./gradlew :terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest

# Build debug APKs (arm64-v8a, armeabi-v7a, & x86_64)
./gradlew :app:assembleDebug

# Optional: build as a side-by-side clone package
./gradlew :app:assembleDebug -PtermuxPackageName=com.batuhantrkgl.ghostty
```

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — module map, JNI snapshot contract, clone compatibility, and benchmarks
- [DESIGN.md](DESIGN.md) — visual identity, config keys, themes, BottomSheets, Extra Keys, and notifications
- [DISTRIBUTION.md](DISTRIBUTION.md) — release signing, Obtainium, IzzyOnDroid, and F-Droid submission checklists
- [AGENTS.md](AGENTS.md) — repository layout and workflow guide for AI coding agents
- [RULES.md](RULES.md) — JNI ABI sync, thread-safety, and upstream diff hygiene rules

## Support

If `ghostty-termux` is useful to you, consider supporting development:

<a href="https://buymeacoffee.com/batuhantrkgl">
  <img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy Me A Coffee" height="45">
</a>

## License

Released under the [GNU General Public License v3.0](LICENSE) (matching upstream `termux/termux-app`).
`libghostty-vt` is © Ghostty contributors under the MIT License.
