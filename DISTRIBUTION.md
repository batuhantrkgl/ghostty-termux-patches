# Distribution & Release Checklist

This guide covers every distribution channel for **Ghostty for Android (`ghostty-termux`)**: GitHub Releases, Obtainium, IzzyOnDroid, and official F-Droid.

## 1. Release Keystore Setup (Required for IzzyOnDroid & F-Droid)

`app/build.gradle` automatically uses a release keystore when these environment variables are present:

| Variable | Buildkite Secret Name | Purpose |
|---|---|---|
| `SIGNING_KEYSTORE_PATH` | `GHOSTTY_SIGNING_KEYSTORE_B64` (base64-decoded by `.buildkite/pipeline.yml`) | Path to `.jks` keystore |
| `SIGNING_STORE_PASSWORD` | `GHOSTTY_SIGNING_STORE_PASSWORD` | Keystore password |
| `SIGNING_KEY_ALIAS` | `GHOSTTY_SIGNING_KEY_ALIAS` | Key alias |
| `SIGNING_KEY_PASSWORD` | `GHOSTTY_SIGNING_KEY_PASSWORD` | Key password |

Generate a dedicated keystore on a machine with JDK installed (never commit `.jks` files or passwords):

```sh
keytool -genkeypair -v \
  -keystore ghostty-release.jks \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -alias ghostty

base64 -w0 ghostty-release.jks | bk secret create --no-input \
  --cluster-uuid=acc4efdc-553f-48c7-aa2b-f6fed1c8db35 \
  --key=GHOSTTY_SIGNING_KEYSTORE_B64 \
  --value-file -
```

Repeat `bk secret create` for `GHOSTTY_SIGNING_STORE_PASSWORD`, `GHOSTTY_SIGNING_KEY_ALIAS`, and `GHOSTTY_SIGNING_KEY_PASSWORD`.

Then trigger a signed release build on Buildkite with:
- `RELEASE_BUILD=1`
- `RELEASE_TAG=v0.2.0`
- `TERMUX_PACKAGE_NAME=com.batuhantrkgl.ghostty` (optional, for side-by-side install with stock Termux)

## 2. Obtainium (Live Now)

Users can subscribe directly with one tap:

```text
https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/batuhantrkgl/ghostty-termux-patches
```

Obtainium picks up APKs directly from GitHub Releases and notifies users on new `v*` tags.

## 3. IzzyOnDroid Submission Checklist

IzzyOnDroid is the fastest F-Droid–compatible repository. Requirements:

- [x] Signed release APKs (no debug keystore) attached to GitHub Releases (`arm64-v8a`, `armeabi-v7a`, `x86_64`)
- [x] Unique `applicationId` (`com.batuhantrkgl.ghostty`) so it does not collide with `com.termux`
- [x] Fastlane metadata present (`fastlane/metadata/android/en-US/` — staged in this repo under `fastlane/metadata/android/en-US/` for Ghostty)
- [x] At least 2 phone screenshots in `fastlane/metadata/android/en-US/images/phoneScreenshots/` (4 screenshots added)
- [x] Submission request on Codeberg: `https://codeberg.org/IzzyOnDroid/repodata/issues/1310` — **declined** (`status/declined`, `llm/substantial`) under IzzyOnDroid's [App Inclusion AI Policy](https://izzyondroid.org/docs/general/AppInclusionPolicy/). Use our self-hosted F-Droid repo (§5) for F-Droid / Droid-ify / Neo Store users instead.

## 4. Official F-Droid Submission Checklist

F-Droid builds everything from source on its own infrastructure:

- [ ] Dedicated full-source repo (or reproducible patch application inside `fdroiddata` recipe)
- [x] Unique `applicationId` (`com.batuhantrkgl.ghostty`)
- [x] Build `libghostty-vt.a` from pinned Ghostty source commit using Zig + NDK during CI build (`BUILD_LIBGHOSTTY_VT=1`)
- [x] Remove `testkey_untrusted.jks` from release signing path (already handled by `app/build.gradle`)
- [x] Opened F-Droid RFP issue: `https://gitlab.com/fdroid/rfp/-/work_items/5217` (draft metadata recipe in `docs/submissions/fdroid-metadata-com.batuhantrkgl.ghostty.yml`)
- [ ] Add `metadata/com.batuhantrkgl.ghostty.yml` MR to `https://gitlab.com/fdroid/fdroiddata`
- [ ] Enable **Build tags** in Buildkite pipeline settings and replace `GITHUB_TOKEN` with a long-lived fine-grained PAT (`contents: write`)

## 5. Self-Hosted F-Droid Repository (Live Now)

Hosted on GitHub Pages (`gh-pages` branch) and automatically updated on every `RELEASE_BUILD=1` build by `tools/publish_fdroid_repo.sh` (or standalone via `FDROID_ONLY=1`):

- **Landing page / 1-tap add:** `https://batuhantrkgl.github.io/ghostty-termux-patches/`
- **Repo URL:** `https://batuhantrkgl.github.io/ghostty-termux-patches/fdroid/repo`
- **SHA-256 Fingerprint:** `4E7161F0D4DA63015FFE21E68A2DBFE3BF2C977081120390C9AD4DB4B527FE1C`
- Works directly in **F-Droid**, **Droid-ify**, and **Neo Store**.

## 6. Community Lists & Other Stores

- [x] **Awesome-Termux PR:** `https://github.com/T4P4N/Awesome-Termux/pull/18`
- [ ] **`offa/android-foss`:** Wait until 6+ months active development (started Dec 2026 → eligible June 2027) per their `CONTRIBUTING.md`
- [ ] **APKMirror:** Manual web upload at `https://www.apkmirror.com/apk-upload/`
- [ ] **AlternativeTo:** Manual listing at `https://alternativeto.net/manage-item/`
- [ ] **Accrescent:** Optional later onboarding request once F-Droid/IzzyOnDroid settle

## 7. Fastlane Metadata Files

Staged under `fastlane/metadata/android/en-US/`:
- `title.txt` — App name (`Ghostty for Android`)
- `short_description.txt` — ≤ 80 chars
- `full_description.txt` — Store description for IzzyOnDroid / F-Droid
- `changelogs/default.txt` — Latest release notes
