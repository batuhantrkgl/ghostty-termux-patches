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
API="https://api.github.com/repos/${REPO}"
AUTH_HEADER="Authorization: Bearer ${TOKEN}"
ACCEPT_HEADER="Accept: application/vnd.github+json"

RELEASE_JSON="$(curl -fsSL -H "${AUTH_HEADER}" -H "${ACCEPT_HEADER}" "${API}/releases/tags/${TAG}" 2>/dev/null || true)"
if [[ -z "${RELEASE_JSON}" ]]; then
  PAYLOAD="$(python3 -c 'import json,sys; print(json.dumps({"tag_name": sys.argv[1], "name": "Ghostty for Android " + sys.argv[1], "body": "Automated Buildkite release for `" + sys.argv[1] + "`. Verify downloads with `SHA256SUMS.txt`.", "generate_release_notes": True}))' "${TAG}")"
  RELEASE_JSON="$(curl -fsSL -X POST -H "${AUTH_HEADER}" -H "${ACCEPT_HEADER}" -H "Content-Type: application/json" -d "${PAYLOAD}" "${API}/releases")"
fi

UPLOAD_URL="$(printf '%s' "${RELEASE_JSON}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["upload_url"].split("{")[0])')"
RELEASE_ID="$(printf '%s' "${RELEASE_JSON}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')"

# Delete existing matching assets so uploads can replace cleanly (--clobber equivalent)
EXISTING_ASSETS="$(curl -fsSL -H "${AUTH_HEADER}" -H "${ACCEPT_HEADER}" "${API}/releases/${RELEASE_ID}/assets")"

upload_file() {
  local filepath="$1"
  local filename
  filename="$(basename "${filepath}")"
  local existing_id
  existing_id="$(printf '%s' "${EXISTING_ASSETS}" | python3 -c 'import json,sys; name=sys.argv[1]; print(next((str(a["id"]) for a in json.load(sys.stdin) if a["name"]==name), ""))' "${filename}")"
  if [[ -n "${existing_id}" ]]; then
    curl -fsSL -X DELETE -H "${AUTH_HEADER}" -H "${ACCEPT_HEADER}" "${API}/releases/assets/${existing_id}"
  fi
  echo "Uploading ${filename}..."
  curl -fsSL -X POST \
    -H "${AUTH_HEADER}" \
    -H "${ACCEPT_HEADER}" \
    -H "Content-Type: application/octet-stream" \
    --data-binary "@${filepath}" \
    "${UPLOAD_URL}?name=${filename}" >/dev/null
}

for apk in "${DIST_DIR}"/*.apk; do
  [[ -f "${apk}" ]] && upload_file "${apk}"
done
upload_file "${DIST_DIR}/SHA256SUMS.txt"

echo "==> Release published: https://github.com/${REPO}/releases/tag/${TAG}"
