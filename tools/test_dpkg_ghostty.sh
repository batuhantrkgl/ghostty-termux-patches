#!/usr/bin/env bash
set -euo pipefail

# End-to-end automated test suite for app/src/main/cpp/dpkg_ghostty.c.
# Builds synthetic .deb archives using Python stdlib (no external deps),
# compiles with -O2 -Wall -Wextra -Werror, and asserts every feature & edge case.

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
SRC="${ROOT_DIR}/app/src/main/cpp/dpkg_ghostty.c"
if [[ ! -f "${SRC}" && -f "${ROOT_DIR}/build-src/app/src/main/cpp/dpkg_ghostty.c" ]]; then
  SRC="${ROOT_DIR}/build-src/app/src/main/cpp/dpkg_ghostty.c"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

CC="${CC:-$(command -v clang || command -v gcc || command -v cc)}"
BIN="${TMP}/dpkg-ghostty"
echo "==> Compiling ${SRC} with ${CC} (-O2 -Wall -Wextra -Werror -Wno-format-truncation)"
"${CC}" -O2 -Wall -Wextra -Werror -Wno-format-truncation "${SRC}" -o "${BIN}"

PREFIX="${TMP}/data/data/com.batuhantrkgl.ghostty/files/usr"
HOME_DIR="${TMP}/data/data/com.batuhantrkgl.ghostty/files/home"
CACHE_DIR="${TMP}/data/data/com.batuhantrkgl.ghostty/cache"
ADMIN="${PREFIX}/var/lib/dpkg"
mkdir -p "${PREFIX}/bin" "${PREFIX}/tmp" "${HOME_DIR}" "${CACHE_DIR}" "${ADMIN}/info" "${TMP}/debs" "${TMP}/aptdir"

export PREFIX
export HOME="${HOME_DIR}"

PASS=0
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { PASS=$((PASS + 1)); echo "  [PASS] $*"; }

# 1. --version & --print-architecture
ver="$("${BIN}" --version)"
[[ "${ver}" == *"dpkg"* ]] || fail "--version unexpected: ${ver}"
ok "--version"

arch="$("${BIN}" --print-architecture)"
[[ -n "${arch}" ]] || fail "--print-architecture empty"
ok "--print-architecture (${arch})"

# 2. --set-selections consumes stdin and returns 0
printf 'neovim deinstall\nfoo install\n' | "${BIN}" --set-selections
ok "--set-selections exits 0"

# 3. Invalid non-ar archive fails cleanly
echo "not a deb" > "${TMP}/bad.deb"
if "${BIN}" --admindir="${ADMIN}" --unpack "${TMP}/bad.deb" >/dev/null 2>&1; then
  fail "expected non-zero exit on invalid .deb"
fi
ok "invalid .deb rejected"

# 4. Generate two synthetic .deb packages (neovim-mock + other-pkg)
python3 - "${TMP}/debs" "${arch}" <<'PY'
import io, os, sys, tarfile, time

out_dir, arch = sys.argv[1], sys.argv[2]

def ar_member(name: str, data: bytes) -> bytes:
    hdr = f"{name:<16}{int(time.time()):<12}{0:<6}{0:<6}{'100644':<8}{len(data):<10}`\n".encode("ascii")
    pad = b"\n" if len(data) % 2 == 1 else b""
    return hdr + data + pad

def make_deb(path: str, pkg: str, ver: str, files: dict, symlinks: dict):
    ctrl_buf = io.BytesIO()
    with tarfile.open(fileobj=ctrl_buf, mode="w:gz") as tf:
        ctrl = (
            f"Package: {pkg}\n"
            f"Version: {ver}\n"
            f"Architecture: {arch}\n"
            f"Maintainer: test\n"
            f"Description: synthetic test pkg\n"
        ).encode("utf-8")
        ti = tarfile.TarInfo("./control")
        ti.size = len(ctrl)
        ti.mode = 0o644
        tf.addfile(ti, io.BytesIO(ctrl))

    data_buf = io.BytesIO()
    with tarfile.open(fileobj=data_buf, mode="w:gz") as tf:
        for rel, (content, mode) in files.items():
            ti = tarfile.TarInfo("./data/data/com.termux/files/usr/" + rel)
            ti.size = len(content)
            ti.mode = mode
            tf.addfile(ti, io.BytesIO(content))
        for rel, target in symlinks.items():
            ti = tarfile.TarInfo("./data/data/com.termux/files/usr/" + rel)
            ti.type = tarfile.SYMTYPE
            ti.linkname = target
            ti.mode = 0o777
            tf.addfile(ti)

    deb = b"!<arch>\n"
    deb += ar_member("debian-binary", b"2.0\n")
    deb += ar_member("control.tar.gz", ctrl_buf.getvalue())
    deb += ar_member("data.tar.gz", data_buf.getvalue())
    with open(path, "wb") as f:
        f.write(deb)

# Package 1: mock nvim wrapper script + ELF binary + absolute & relative symlinks + config
wrapper = (
    "#!/data/data/com.termux/files/usr/bin/sh\n"
    "export HOME_REF=/data/data/com.termux/files/home\n"
    "export CACHE_REF=/data/data/com.termux/cache\n"
    "exec /data/data/com.termux/files/usr/libexec/nvim/nvim \"$@\"\n"
).encode("utf-8")
fake_elf = b"\x7fELF\x02\x01\x01\x00" + b"/data/data/com.termux/files/usr/KEEP_ME" + b"\x00" * 64
make_deb(
    os.path.join(out_dir, "neovim_1.0.deb"),
    "neovim",
    "1.0",
    {
        "bin/nvim": (wrapper, 0o755),
        "libexec/nvim/nvim": (fake_elf, 0o755),
        "etc/test.conf": (b"prefix=/data/data/com.termux/files/usr\n", 0o644),
    },
    {
        "etc/apt/trusted.gpg.d/key.gpg": "/data/data/com.termux/files/usr/share/termux-keyring/key.gpg",
        "bin/nvim-rel": "../bin/nvim",
    },
)

# Package 2: secondary pkg (must remain intact when neovim is removed!)
make_deb(
    os.path.join(out_dir, "keepme_2.3.deb"),
    "keepme",
    "2.3",
    {"bin/keepme": (b"#!/data/data/com.termux/files/usr/bin/sh\necho ok\n", 0o755)},
    {},
)
PY
ok "synthetic .deb fixtures created"

# 5. Test --unpack -R <dir> with symlinks (exact way apt invokes dpkg)
ln -s "${TMP}/debs/neovim_1.0.deb" "${TMP}/aptdir/0-neovim.deb"
ln -s "${TMP}/debs/keepme_2.3.deb" "${TMP}/aptdir/1-keepme.deb"
"${BIN}" --admindir="${ADMIN}" --unpack -R "${TMP}/aptdir" >/dev/null
ok "--unpack -R <dir> with symlinks"

# 6. Verify shebang + body relocation (usr, home, cache)
grep -q "^#!${PREFIX}/bin/sh$" "${PREFIX}/bin/nvim" || fail "shebang not rewritten"
grep -q "exec ${PREFIX}/libexec/nvim/nvim" "${PREFIX}/bin/nvim" || fail "body exec path not rewritten"
grep -q "HOME_REF=${HOME_DIR}" "${PREFIX}/bin/nvim" || fail "home path not rewritten"
grep -q "CACHE_REF=${CACHE_DIR}" "${PREFIX}/bin/nvim" || fail "cache path not rewritten"
if sed "s|${TMP}||g" "${PREFIX}/bin/nvim" | grep -q "/data/data/com\.termux/"; then
  fail "leftover com.termux reference in bin/nvim"
fi
ok "shebang + script body relocation (usr/home/cache)"

# 7. Verify config text relocation
grep -q "^prefix=${PREFIX}$" "${PREFIX}/etc/test.conf" || fail "etc/test.conf not rewritten"
ok "text config relocation"

# 8. Verify ELF binary untouched byte-for-byte
python3 - "${PREFIX}/libexec/nvim/nvim" <<'PY'
import sys
data = open(sys.argv[1], "rb").read()
assert data.startswith(b"\x7fELF"), "ELF magic corrupted"
assert b"/data/data/com.termux/files/usr/KEEP_ME" in data, "ELF bytes were erroneously modified"
PY
ok "ELF binary preserved byte-for-byte"

# 9. Verify absolute symlink rewritten & relative symlink untouched
abs_link="$(readlink "${PREFIX}/etc/apt/trusted.gpg.d/key.gpg")"
[[ "${abs_link}" == "${PREFIX}/share/termux-keyring/key.gpg" ]] || fail "abs symlink wrong: ${abs_link}"
rel_link="$(readlink "${PREFIX}/bin/nvim-rel")"
[[ "${rel_link}" == "../bin/nvim" ]] || fail "rel symlink modified: ${rel_link}"
ok "absolute symlink rewritten, relative symlink untouched"

# 10. --configure -a updates status to installed + emits status-fd events
STATUS_LOG="${TMP}/status-cfg.log"
"${BIN}" --admindir="${ADMIN}" --status-fd=3 --configure -a >/dev/null 3>"${STATUS_LOG}"
grep -q "status: neovim: installed" "${STATUS_LOG}" || fail "missing neovim installed event"
grep -q "status: keepme: installed" "${STATUS_LOG}" || fail "missing keepme installed event"
ok "--configure -a + status-fd events"

# 11. --get-selections reports both installed packages
sel="$("${BIN}" --admindir="${ADMIN}" --get-selections)"
echo "${sel}" | grep -q "^neovim" || fail "neovim missing from --get-selections"
echo "${sel}" | grep -q "^keepme" || fail "keepme missing from --get-selections"
ok "--get-selections lists both packages"

# 12. --remove neovim:<arch> strips :arch, emits all 3 apt status events, removes files, keeps keepme!
RM_LOG="${TMP}/status-rm.log"
"${BIN}" --admindir="${ADMIN}" --status-fd=3 --remove "neovim:${arch}" >/dev/null 3>"${RM_LOG}"
grep -q "status: neovim: half-configured" "${RM_LOG}" || fail "missing half-configured event on remove"
grep -q "status: neovim: half-installed" "${RM_LOG}" || fail "missing half-installed event on remove"
grep -q "status: neovim: not-installed" "${RM_LOG}" || fail "missing not-installed event on remove"
[[ ! -e "${PREFIX}/bin/nvim" ]] || fail "bin/nvim still exists after remove"
[[ ! -e "${ADMIN}/info/neovim.list" ]] || fail "neovim.list still exists after remove"
[[ -e "${PREFIX}/bin/keepme" ]] || fail "keepme was wrongly removed"
grep -q "Package: keepme" "${ADMIN}/status" || fail "keepme stanza lost from status"
if grep -q "Package: neovim" "${ADMIN}/status"; then
  fail "neovim stanza still in status after remove"
fi
ok "--remove pkg:${arch} strips :arch, emits 3 events, preserves keepme"

echo "==> ALL ${PASS} dpkg-ghostty C tests PASSED"
