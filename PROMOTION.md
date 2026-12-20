# Launch & Promotion Kit

Ready-to-post drafts for sharing **Ghostty for Android (`ghostty-termux-patches`)** v0.1.0.
Before posting to Reddit / Hacker News, record a 15–30s demo clip showing: Kitty graphics, `Ctrl+Alt+O` Command Palette, switching a theme live, and opening the `≡` Sessions sheet.

---

## 1. Reddit (`r/termux`, `r/androidapps`, `r/commandline`)

**Title:**
> I integrated Ghostty's `libghostty-vt` into Termux on Android (Kitty graphics, Command Palette, TokyoNight UI, benchmarks)

**Body:**
> I built an unofficial overlay on top of `termux/termux-app` that replaces the Java terminal engine with native **`libghostty-vt`** (compiled with Zig + Android NDK over JNI).
>
> **What's included in v0.1.0:**
> - Native `libghostty-vt` core (`arm64-v8a` & `x86_64`) with 24-bit truecolor, overline (`SGR 53`), and Kitty keyboard protocol
> - Kitty graphics protocol (inline RGBA8888, 64 MiB capped, local file reads disabled)
> - Live `~/.config/ghostty/config` parser + 8 bundled themes (TokyoNight, Catppuccin Mocha/Latte, Dracula, Gruvbox Dark, Nord, OneHalfDark, Solarized Dark)
> - Fuzzy Command Palette (`Ctrl+Alt+O`), SSH/quick-command profiles, and in-terminal Find (`Ctrl+Alt+F`)
> - Flat borderless Extra Keys bar that adapts live to light/dark themes
> - Gesture-friendly `≡` Sessions bottom sheet (fixes the Android back-gesture vs left drawer conflict)
> - Dual-channel notifications (`InboxStyle`, Wake Lock / New Session / Exit, throttled bell & exit alerts)
>
> **On-device benchmarks (`dumpsys gfxinfo` / `meminfo`):**
> - Frame time p50/p90/p95: `38/69/113 ms` → **`15/22/36 ms`**
> - Janky frames: `53.9%` → **`28.6%`**
> - CPU: `62.0%` → **`24.1%`**
> - Total PSS RAM: `99.4 MB` → **`71.5 MB`**
>
> **Heads-up:** v0.1.0 APKs are debug-signed with `com.termux` (back up data & uninstall stock Termux first). Side-by-side builds (`-PtermuxPackageName=com.batuhantrkgl.ghostty`), signed releases, and IzzyOnDroid submission are next.
>
> Repo & Release: https://github.com/batuhantrkgl/ghostty-termux-patches
> Obtainium 1-tap: https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/batuhantrkgl/ghostty-termux-patches

---

## 2. Hacker News (`Show HN`)

**Title:**
> Show HN: Ghostty (libghostty-vt) running inside Termux on Android

**URL:**
> `https://github.com/batuhantrkgl/ghostty-termux-patches`

**First comment:**
> This is a small patch + overlay repo on top of `termux/termux-app` that swaps in `libghostty-vt` via JNI (`arm64-v8a` & `x86_64`) while keeping Termux's PTY/package environment.
>
> A few technical notes:
> - Zero-alloc `System.arraycopy` grid snapshot across JNI + coalesced background rects + run-batched `char[]` `drawText` calls + 16 ms (~60 Hz) frame pacing brought p95 frame times from 113 ms down to 36 ms and PSS memory from 99.4 MB to 71.5 MB on ARM64.
> - Kitty graphics protocol works with a 64 MiB cap and local file reads disabled.
> - Clone-package support sets `LD_LIBRARY_PATH`, `TERMINFO`, `TERMINFO_DIRS`, and `APT_CONFIG` so it can be compiled side-by-side (`-PtermuxPackageName=com.batuhantrkgl.ghostty`).
> - CI runs 139 Ghostty JVM unit tests and builds both ABIs in Buildkite (`ghcr.io/cirruslabs/android-sdk:35`).
>
> Currently v0.1.0 ships debug-signed `com.termux` APKs; next up are a dedicated release keystore, side-by-side default package ID, and IzzyOnDroid. Happy to answer questions about the JNI layer or rendering tradeoffs.

---

## 3. Ghostty Discussions (Community Show & Tell)

**Title:**
> Unofficial community project: `libghostty-vt` running on Android over Termux

**Body:**
> Sharing an unofficial experiment I've been building: **`ghostty-termux-patches`**, a clean overlay on `termux/termux-app` embedding `libghostty-vt` via JNI (`arm64-v8a` & `x86_64`).
>
> Supports Kitty graphics & keyboard protocols, `~/.config/ghostty/config`, 8 bundled themes, Command Palette (`Ctrl+Alt+O`), in-terminal Find (`Ctrl+Alt+F`), and 139 JVM unit tests.
>
> Repo: https://github.com/batuhantrkgl/ghostty-termux-patches
> Release v0.1.0: https://github.com/batuhantrkgl/ghostty-termux-patches/releases/tag/v0.1.0

---

## 4. `awesome-termux` PR Entry

```markdown
- [ghostty-termux-patches](https://github.com/batuhantrkgl/ghostty-termux-patches) - Clean overlay embedding Ghostty's `libghostty-vt` engine into Termux with Kitty graphics, live config/themes, Command Palette, Find, and theme-adaptive UI.
```
