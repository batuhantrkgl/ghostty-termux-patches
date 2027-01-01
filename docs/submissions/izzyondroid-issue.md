<!-- Submit at: https://codeberg.org/IzzyOnDroid/repodata/issues/new -->
**Title:** Add Ghostty for Android (`com.batuhantrkgl.ghostty`)

* **App Name:** Ghostty for Android
* **Package ID:** `com.batuhantrkgl.ghostty`
* **Source Code:** https://github.com/batuhantrkgl/ghostty-termux-patches (overlay on pinned upstream `termux/termux-app` commit in `BASE_COMMIT.txt`)
* **Issue Tracker:** https://github.com/batuhantrkgl/ghostty-termux-patches/issues
* **Releases (APK):** https://github.com/batuhantrkgl/ghostty-termux-patches/releases
* **License:** GPL-3.0-only (with `libghostty-vt` under MIT)
* **Category:** Terminal / System / Development
* **Latest Version:** `0.5.13` (`versionCode` `5013`, tag `v0.5.13`)
* **ABIs:** Split per-ABI signed release APKs (`arm64-v8a`, `armeabi-v7a`, `x86_64`) + `SHA256SUMS.txt`
* **Anti-Features:** None (no ads, no trackers, no proprietary dependencies; built from source in CI including `libghostty-vt.a` via Zig + Android NDK)
* **Fastlane Metadata:** Included in repo under `fastlane/metadata/android/en-US/` with 4 phone screenshots

### Description
`ghostty-termux` embeds Ghostty's native `libghostty-vt` VT engine inside Termux's PTY/package environment, using a unique package ID (`com.batuhantrkgl.ghostty`) so it installs side-by-side with stock Termux (`com.termux`). Includes Kitty graphics & keyboard protocols, live config/theme picker, fuzzy Command Palette, in-terminal Find, flat borderless Extra Keys, built-in core `Termux:API` IPC shims, opt-in `~/.termux/boot/` runner, `~/.shortcuts/` home-screen AppWidget, `colors.properties`/font family support, and automatic `proot` wrapping for static Linux ELFs.
