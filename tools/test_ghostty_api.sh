#!/usr/bin/env bash
set -euo pipefail

# End-to-end test for app/src/main/cpp/ghostty_api.c using a Python AF_UNIX mock server.
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
SRC="${ROOT_DIR}/app/src/main/cpp/ghostty_api.c"
if [[ ! -f "${SRC}" && -f "${ROOT_DIR}/build-src/app/src/main/cpp/ghostty_api.c" ]]; then
  SRC="${ROOT_DIR}/build-src/app/src/main/cpp/ghostty_api.c"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

CC="${CC:-$(command -v clang || command -v gcc || command -v cc)}"
BIN="${TMP}/ghostty-api"

echo "==> Compiling ${SRC} with ${CC} (-O2 -Wall -Wextra -Werror)"
"${CC}" -O2 -Wall -Wextra -Werror -std=c11 -fPIE -pie \
  -Wl,-z,max-page-size=16384 \
  "${SRC}" -o "${BIN}"

python3 - "${BIN}" "${TMP}/api.sock" <<'PY'
import os, socket, struct, subprocess, sys, threading

bin_path, sock_path = sys.argv[1], sys.argv[2]

def read_exact(conn, n):
    out = bytearray()
    while len(out) < n:
        chunk = conn.recv(n - len(out))
        if not chunk:
            raise EOFError("short read")
        out.extend(chunk)
    return bytes(out)

received = []

def serve(count):
    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    srv.bind(sock_path)
    srv.listen(4)
    for _ in range(count):
        conn, _ = srv.accept()
        argc = struct.unpack(">I", read_exact(conn, 4))[0]
        args = []
        for _ in range(argc):
            alen = struct.unpack(">I", read_exact(conn, 4))[0]
            args.append(read_exact(conn, alen).decode("utf-8"))
        slen = struct.unpack(">I", read_exact(conn, 4))[0]
        stdin_data = read_exact(conn, slen)
        received.append((args, stdin_data))
        if args[0] == "clipboard-get":
            rc, out, err = 0, b"hello\nworld", b""
        elif args[0] == "clipboard-set":
            rc, out, err = 0, b"", b""
        else:
            rc, out, err = 3, b"ok", b"warn"
        conn.sendall(struct.pack(">BI", rc, len(out)) + out + struct.pack(">I", len(err)) + err)
        conn.close()
    srv.close()

t = threading.Thread(target=serve, args=(3,), daemon=True)
t.start()

env = dict(os.environ)
env["GHOSTTY_API_SOCK"] = sock_path

# 1. clipboard-get returns binary-safe stdout
r1 = subprocess.run([bin_path, "clipboard-get"], env=env, capture_output=True)
assert r1.returncode == 0 and r1.stdout == b"hello\nworld" and r1.stderr == b"", r1

# 2. clipboard-set sends stdin verbatim (including UTF-8 and trailing newline)
payload = "merhaba 🌍\nline2\n".encode("utf-8")
r2 = subprocess.run([bin_path, "clipboard-set"], env=env, input=payload, capture_output=True)
assert r2.returncode == 0, r2

# 3. custom exit code + stderr propagation
r3 = subprocess.run([bin_path, "toast", "hi there"], env=env, capture_output=True)
assert r3.returncode == 3 and r3.stdout == b"ok" and r3.stderr == b"warn", r3

t.join(timeout=5)
assert received[0] == (["clipboard-get"], b""), received[0]
assert received[1] == (["clipboard-set"], payload), received[1]
assert received[2] == (["toast", "hi there"], b""), received[2]
print("==> ALL ghostty-api C IPC tests PASSED")
PY
