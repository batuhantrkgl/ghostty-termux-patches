#!/usr/bin/env bash
set -euo pipefail

TAG="${RELEASE_TAG:-${BUILDKITE_TAG:-}}"
if [[ -z "${TAG}" ]]; then
  echo "No RELEASE_TAG or BUILDKITE_TAG set; skipping GitHub Release upload."
  exit 0
fi

REPO="${GITHUB_REPO:-batuhantrkgl/ghostty-termux-patches}"
DIST_DIR="${DIST_DIR:-dist}"

if [[ ! -d "${DIST_DIR}" ]]; then
  echo "Error: ${DIST_DIR} does not exist." >&2
  exit 1
fi

TOKEN="${GITHUB_TOKEN:-$(buildkite-agent secret get GITHUB_TOKEN 2>/dev/null || true)}"
if [[ -z "${TOKEN}" ]]; then
  echo "Error: GITHUB_TOKEN not set in environment or Buildkite secrets." >&2
  exit 1
fi

echo "==> Generating SHA256SUMS.txt"
(cd "${DIST_DIR}" && sha256sum *.apk > SHA256SUMS.txt)
cat "${DIST_DIR}/SHA256SUMS.txt"

echo "==> Publishing GitHub Release ${TAG} on ${REPO}"
GH_TOKEN="${TOKEN}" gh release view "${TAG}" --repo "${REPO}" >/dev/null 2>&1 || \
  GH_TOKEN="${TOKEN}" gh release create "${TAG}" \
    --repo "${REPO}" \
    --title "Ghostty for Android ${TAG}" \
    --generate-notes \
    --notes "Automated Buildkite release for \`${TAG}\`. Verify downloads with \`SHA256SUMS.txt\`."

GH_TOKEN="${TOKEN}" gh release upload "${TAG}" "${DIST_DIR}"/*.apk "${DIST_DIR}/SHA256SUMS.txt" \
  --repo "${REPO}" \
  --clobber

echo "==> Release published: https://github.com/${REPO}/releases/tag/${TAG}"
