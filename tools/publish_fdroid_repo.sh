#!/usr/bin/env bash
set -euo pipefail

# Builds and publishes a static F-Droid repository (compatible with F-Droid,
# Droid-ify, and Neo Store) onto the `gh-pages` branch using Buildkite's
# existing release signing keystore. Never commits keystores or passwords.

REPO="${GITHUB_REPO:-batuhantrkgl/ghostty-termux-patches}"
SITE_URL="https://batuhantrkgl.github.io/ghostty-termux-patches"
REPO_URL="${SITE_URL}/fdroid/repo"
DIST_DIR="${DIST_DIR:-dist}"
TAG="${RELEASE_TAG:-${BUILDKITE_TAG:-}}"

TOKEN="${GITHUB_TOKEN:-$(buildkite-agent secret get GITHUB_TOKEN 2>/dev/null || true)}"
if [[ -z "${TOKEN}" ]]; then
  echo "Error: GITHUB_TOKEN not set." >&2
  exit 1
fi

KS_PATH="${SIGNING_KEYSTORE_PATH:-}"
STORE_PASS="${SIGNING_STORE_PASSWORD:-}"
KEY_ALIAS="${SIGNING_KEY_ALIAS:-}"
KEY_PASS="${SIGNING_KEY_PASSWORD:-}"
if [[ -z "${KS_PATH}" || ! -f "${KS_PATH}" || -z "${STORE_PASS}" || -z "${KEY_ALIAS}" || -z "${KEY_PASS}" ]]; then
  echo "Error: signing keystore env vars missing; skipping F-Droid repo publish." >&2
  exit 1
fi

WORK="$(mktemp -d)"
cleanup() { rm -rf "${WORK}"; }
trap cleanup EXIT

FDROID_DIR="${WORK}/fdroid"
mkdir -p "${FDROID_DIR}/repo" "${FDROID_DIR}/metadata/com.batuhantrkgl.ghostty/en-US/phoneScreenshots"

# Collect APKs from dist/ or download the requested/latest GitHub release.
APK_COUNT="$(find "${DIST_DIR}" -maxdepth 1 -name '*.apk' 2>/dev/null | wc -l || true)"
if [[ "${APK_COUNT}" -gt 0 ]]; then
  cp "${DIST_DIR}"/*.apk "${FDROID_DIR}/repo/"
else
  if [[ -n "${TAG}" ]]; then
    REL_API="https://api.github.com/repos/${REPO}/releases/tags/${TAG}"
  else
    REL_API="https://api.github.com/repos/${REPO}/releases/latest"
  fi
  echo "==> Fetching APKs from ${REL_API}"
  REL_JSON="$(curl -fsSL -H "Authorization: Bearer ${TOKEN}" -H "Accept: application/vnd.github+json" "${REL_API}")"
  TAG="$(printf '%s' "${REL_JSON}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["tag_name"])')"
  printf '%s' "${REL_JSON}" | python3 -c '
import json, sys
for a in json.load(sys.stdin).get("assets", []):
    if a["name"].endswith(".apk"):
        print(a["name"], a["browser_download_url"])
' | while read -r name url; do
    echo "Downloading ${name}..."
    curl -fsSL -o "${FDROID_DIR}/repo/${name}" "${url}"
  done
fi

# Copy Fastlane metadata so F-Droid / Droid-ify / Neo Store display descriptions & screenshots.
if [[ -d fastlane/metadata/android/en-US ]]; then
  cp fastlane/metadata/android/en-US/short_description.txt "${FDROID_DIR}/metadata/com.batuhantrkgl.ghostty/en-US/summary.txt" 2>/dev/null || true
  cp fastlane/metadata/android/en-US/full_description.txt "${FDROID_DIR}/metadata/com.batuhantrkgl.ghostty/en-US/description.txt" 2>/dev/null || true
  cp fastlane/metadata/android/en-US/title.txt "${FDROID_DIR}/metadata/com.batuhantrkgl.ghostty/en-US/name.txt" 2>/dev/null || true
  cp fastlane/metadata/android/en-US/images/phoneScreenshots/*.png "${FDROID_DIR}/metadata/com.batuhantrkgl.ghostty/en-US/phoneScreenshots/" 2>/dev/null || true
fi

# Copy icon from repo if present.
if [[ -f untracked/app/src/main/res/drawable-nodpi/ic_launcher_foreground.png ]]; then
  cp untracked/app/src/main/res/drawable-nodpi/ic_launcher_foreground.png "${FDROID_DIR}/repo/icon.png"
fi

# Compute public SHA-256 certificate fingerprint (safe to publish).
if command -v keytool >/dev/null 2>&1; then
  FP="$(keytool -list -v -keystore "${KS_PATH}" -alias "${KEY_ALIAS}" -storepass "${STORE_PASS}" \
    | awk -F'SHA256: ' '/SHA256:/{gsub(/:/,"",$2); gsub(/ /,"",$2); print $2; exit}')"
else
  FP="$(docker run --rm --entrypoint keytool -v "${KS_PATH}:${KS_PATH}:ro" \
    registry.gitlab.com/fdroid/docker-executable-fdroidserver:master \
    -list -v -keystore "${KS_PATH}" -alias "${KEY_ALIAS}" -storepass "${STORE_PASS}" \
    | awk -F'SHA256: ' '/SHA256:/{gsub(/:/,"",$2); gsub(/ /,"",$2); print $2; exit}')"
fi
if [[ -z "${FP}" ]]; then
  echo "Error: failed extracting SHA-256 fingerprint from keystore." >&2
  exit 1
fi
echo "==> Repo signing certificate fingerprint: ${FP}"

# Write temporary fdroid config.yml (0600, wiped on exit) and build index via fdroidserver.
cat > "${FDROID_DIR}/config.yml" <<EOF
repo_url: "${REPO_URL}"
repo_name: "Ghostty for Android"
repo_description: "Official F-Droid repository for Ghostty for Android (com.batuhantrkgl.ghostty)."
repo_icon: icon.png
archive_older: 0
repo_keyalias: "${KEY_ALIAS}"
keystore: "${KS_PATH}"
keystorepass: "${STORE_PASS}"
keypass: "${KEY_PASS}"
EOF
chmod 600 "${FDROID_DIR}/config.yml"

echo "==> Running fdroid update in Docker"
docker run --rm --entrypoint sh \
  -v "${FDROID_DIR}:/fdroid" \
  -v "${KS_PATH}:${KS_PATH}:ro" \
  -w /fdroid \
  registry.gitlab.com/fdroid/docker-executable-fdroidserver:master \
  -c 'fdroid update --create-metadata --use-date-from-apk && ls -lh repo/'

# Strip secret config before staging into gh-pages.
rm -f "${FDROID_DIR}/config.yml"

SITE_DIR="${WORK}/site"
mkdir -p "${SITE_DIR}/fdroid"
cp -a "${FDROID_DIR}/repo" "${SITE_DIR}/fdroid/repo"
touch "${SITE_DIR}/.nojekyll"

cat > "${SITE_DIR}/index.html" <<EOF
<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Ghostty for Android — F-Droid Repository</title>
  <style>
    body { margin: 0; font-family: system-ui, -apple-system, sans-serif; background: #1a1b26; color: #c0caf5; display: flex; min-height: 100vh; align-items: center; justify-content: center; padding: 24px; }
    .card { max-width: 560px; width: 100%; background: #24283b; border: 1px solid #3b4261; border-radius: 20px; padding: 28px; box-sizing: border-box; }
    h1 { margin: 0 0 8px; font-size: 24px; color: #fff; }
    p { line-height: 1.5; color: #a9b1d6; margin: 8px 0 16px; }
    .btn { display: inline-block; background: #7aa2f7; color: #0f141e; font-weight: 700; text-decoration: none; padding: 12px 18px; border-radius: 999px; margin: 4px 8px 4px 0; }
    .btn-sec { background: #1e222a; color: #f5f5f5; border: 1px solid #3b4261; }
    code { display: block; background: #16161e; border: 1px solid #2f3549; border-radius: 10px; padding: 10px 12px; font-size: 12px; word-break: break-all; color: #7dcfff; margin: 8px 0 14px; }
    .meta { font-size: 12px; color: #787c99; margin-top: 16px; }
  </style>
</head>
<body>
  <div class="card">
    <h1>Ghostty for Android</h1>
    <p>Official F-Droid repository for <strong>com.batuhantrkgl.ghostty</strong> (compatible with F-Droid, Droid-ify, and Neo Store). Latest release: <strong>${TAG:-latest}</strong>.</p>
    <a class="btn" href="fdroidrepos://batuhantrkgl.github.io/ghostty-termux-patches/fdroid/repo?fingerprint=${FP}">Add to F-Droid / Droid-ify</a>
    <a class="btn btn-sec" href="https://github.com/${REPO}/releases/latest">GitHub Releases</a>
    <a class="btn btn-sec" href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/${REPO}">Obtainium</a>
    <p><strong>Repository URL</strong></p>
    <code>${REPO_URL}</code>
    <p><strong>SHA-256 Fingerprint</strong></p>
    <code>${FP}</code>
    <p class="meta">Source: <a style="color:#7aa2f7" href="https://github.com/${REPO}">github.com/${REPO}</a></p>
  </div>
</body>
</html>
EOF

echo "==> Pushing static F-Droid repo to gh-pages branch"
git -C "${SITE_DIR}" init -b gh-pages >/dev/null
git -C "${SITE_DIR}" config user.name "buildkite-bot"
git -C "${SITE_DIR}" config user.email "noreply@buildkite.local"
git -C "${SITE_DIR}" add -A
git -C "${SITE_DIR}" commit -m "Publish F-Droid repo for ${TAG:-latest}" >/dev/null
git -C "${SITE_DIR}" push --force "https://x-access-token:${TOKEN}@github.com/${REPO}.git" gh-pages

# Enable GitHub Pages on gh-pages if not already configured (ignore 409 if already enabled).
curl -fsSL -X POST \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Accept: application/vnd.github+json" \
  -d '{"source":{"branch":"gh-pages","path":"/"}}' \
  "https://api.github.com/repos/${REPO}/pages" >/dev/null || true

echo "==> F-Droid repo published at ${SITE_URL}/"
