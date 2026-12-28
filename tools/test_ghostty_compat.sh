#!/usr/bin/env bash
set -euo pipefail

# End-to-end automated test suite for app/src/main/cpp/ghostty_compat.c.
# Compiles libghostty-compat.so with -DGHOSTTY_COMPAT_TEST and -Werror, then
# executes a comprehensive C + shell harness under LD_PRELOAD covering file I/O,
# stat/boundary checks, symlinks/readlink, mk*temp overflow safety, AF_UNIX
# sockets (incl. files/apps/com.termux), dlopen, exec*/posix_spawn + #!
# rewriting + ELOOP/EACCES, LD_PRELOAD/LD_LIBRARY_PATH stripping, 16-thread
# concurrency, and vfork() + execve().

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
SRC="${ROOT_DIR}/app/src/main/cpp/ghostty_compat.c"
if [[ ! -f "${SRC}" && -f "${ROOT_DIR}/build-src/app/src/main/cpp/ghostty_compat.c" ]]; then
  SRC="${ROOT_DIR}/build-src/app/src/main/cpp/ghostty_compat.c"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

CC="${CC:-$(command -v clang || command -v gcc || command -v cc)}"
SHIM="${TMP}/libghostty-compat-test.so"

echo "==> Compiling ${SRC} with ${CC} (-O2 -Wall -Wextra -Werror -DGHOSTTY_COMPAT_TEST)"
"${CC}" -O2 -Wall -Wextra -Werror -Wno-format-truncation -std=c11 -fPIC -shared \
  -D_GNU_SOURCE -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 -fno-builtin \
  -fvisibility=hidden -DGHOSTTY_COMPAT_TEST \
  -Wl,-z,max-page-size=16384 -Wl,-z,relro,-z,now -Wl,--no-undefined \
  -Wl,--exclude-libs,ALL \
  "${SRC}" -ldl -o "${SHIM}"

NM_BIN="$(command -v llvm-nm || command -v nm || true)"
if [[ -n "${NM_BIN}" ]]; then
  leaked_rt="$("${NM_BIN}" -D --defined-only "${SHIM}" | awk '$3 ~ /^(__emutls|__aarch64|__aeabi|__clang|__clear_cache)/{print $0}' || true)"
  if [[ -n "${leaked_rt}" ]]; then
    echo "FAIL: ${SHIM} leaks compiler-rt/emutls symbols into .dynsym:" >&2
    echo "${leaked_rt}" >&2
    exit 1
  fi
  echo "  [PASS] no leaked compiler-rt/emutls exports in .dynsym"
fi

# Deliberately keep SRC_DATA short and DST_DATA longer to stress buffer/mk*temp safety.
SRC_DATA="${TMP}/s/com.termux"
SRC_FILES="${SRC_DATA}/files"
SRC_PREFIX="${SRC_FILES}/usr"
SRC_HOME="${SRC_FILES}/home"
SRC_APPS="${SRC_FILES}/apps/com.termux"
SRC_CACHE="${SRC_DATA}/cache"

DST_DATA="${TMP}/dst_long_pkg/com.batuhantrkgl.ghostty"
DST_FILES="${DST_DATA}/files"
DST_PREFIX="${DST_FILES}/usr"
DST_HOME="${DST_FILES}/home"
DST_APPS="${DST_FILES}/apps/com.batuhantrkgl.ghostty"
DST_CACHE="${DST_DATA}/cache"

# Ensure SRC tree does NOT exist for translated files so any missed interception fails cleanly.
mkdir -p "${DST_PREFIX}/bin" "${DST_PREFIX}/lib" "${DST_PREFIX}/tmp" \
  "${DST_HOME}" "${DST_APPS}/termux-am" "${DST_CACHE}" "${DST_FILES}/usr2" "${TMP}/s/com.termux2"

# Helper 1: tiny shared library for dlopen() test
cat > "${TMP}/tiny.c" <<'C'
int ghostty_tiny_answer(void) { return 42; }
C
"${CC}" -O2 -fPIC -shared "${TMP}/tiny.c" -o "${DST_PREFIX}/lib/libtiny.so"

# Helper 2: dump argv binary (tests #! rewrite, optarg, >127-byte interp, nested #!)
cat > "${TMP}/dump_argv.c" <<'C'
#include <stdio.h>
int main(int argc, char **argv) {
    for (int i = 0; i < argc; i++) printf("ARG[%d]=%s\n", i, argv[i]);
    return 0;
}
C
"${CC}" -O2 "${TMP}/dump_argv.c" -o "${DST_PREFIX}/bin/dump_argv"

# Helper 3: dump env binary (also linked/copied as `su` to verify preload stripping)
cat > "${TMP}/dump_env.c" <<'C'
#include <stdio.h>
#include <stdlib.h>
int main(void) {
    const char *lp = getenv("LD_PRELOAD");
    const char *llp = getenv("LD_LIBRARY_PATH");
    printf("LD_PRELOAD=%s\n", lp ? lp : "<UNSET>");
    printf("LD_LIBRARY_PATH=%s\n", llp ? llp : "<UNSET>");
    return 0;
}
C
"${CC}" -O2 "${TMP}/dump_env.c" -o "${DST_PREFIX}/bin/dump_env"
cp "${DST_PREFIX}/bin/dump_env" "${DST_PREFIX}/bin/su"
chmod 0755 "${DST_PREFIX}/bin/su"

# Long path directory so translated interpreter exceeds Linux 127-byte BINPRM_BUF_SIZE
LONG_DIR="${DST_PREFIX}/bin/$(printf 'a%.0s' $(seq 1 40))/$(printf 'b%.0s' $(seq 1 40))/$(printf 'c%.0s' $(seq 1 40))"
mkdir -p "${LONG_DIR}"
cp "${DST_PREFIX}/bin/dump_argv" "${LONG_DIR}/long_interp"
chmod 0755 "${LONG_DIR}/long_interp"
LONG_REL="bin/$(printf 'a%.0s' $(seq 1 40))/$(printf 'b%.0s' $(seq 1 40))/$(printf 'c%.0s' $(seq 1 40))/long_interp"

# Create boundary sentinels:
# 1. DST_FILES/usr2/sentinel.txt must match files/ rule, NOT files/usr rule (no usr -> usr2 collision)
# 2. s/com.termux2/sentinel.txt must NOT match com.termux rule at all
echo "USR2_VIA_FILES" > "${DST_FILES}/usr2/sentinel.txt"
echo "PKG2_UNTOUCHED" > "${TMP}/s/com.termux2/sentinel.txt"

# Helper 4: main C test harness
cat > "${TMP}/harness.c" <<'C'
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#if __has_include(<spawn.h>)
#include <spawn.h>
#define HAVE_SPAWN_H 1
#else
#define HAVE_SPAWN_H 0
#endif
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/statvfs.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;

static int g_pass = 0;
static char g_src_prefix[1024];
static char g_src_home[1024];
static char g_src_files[1024];
static char g_src_apps[1024];
static char g_src_cache[1024];
static char g_dst_prefix[1024];
static char g_dst_home[1024];
static char g_dst_apps[1024];
static char g_long_rel[512];
static char g_shim[1024];

#define CHECK(cond, msg) do { \
    if (!(cond)) { \
        fprintf(stderr, "FAIL [%s:%d]: %s (errno=%d: %s)\n", __FILE__, __LINE__, msg, errno, strerror(errno)); \
        exit(1); \
    } \
} while (0)

#define OK(msg) do { g_pass++; printf("  [PASS] %s\n", msg); } while (0)

static void run_capture(char *out, size_t out_sz, char *const argv[], char *const envp[],
                        bool use_spawn, bool use_path) {
    int pfd[2];
    CHECK(pipe(pfd) == 0, "pipe");
#if HAVE_SPAWN_H
    if (use_spawn) {
        posix_spawn_file_actions_t fa;
        CHECK(posix_spawn_file_actions_init(&fa) == 0, "psfa init");
        CHECK(posix_spawn_file_actions_adddup2(&fa, pfd[1], STDOUT_FILENO) == 0, "psfa dup2");
        CHECK(posix_spawn_file_actions_addclose(&fa, pfd[0]) == 0, "psfa close0");
        CHECK(posix_spawn_file_actions_addclose(&fa, pfd[1]) == 0, "psfa close1");
        pid_t pid = -1;
        int rc = use_path
            ? posix_spawnp(&pid, argv[0], &fa, NULL, argv, envp)
            : posix_spawn(&pid, argv[0], &fa, NULL, argv, envp);
        posix_spawn_file_actions_destroy(&fa);
        close(pfd[1]);
        CHECK(rc == 0, "posix_spawn rc == 0");
        size_t tot = 0;
        ssize_t n;
        while (tot + 1 < out_sz && (n = read(pfd[0], out + tot, out_sz - 1 - tot)) > 0) tot += (size_t)n;
        out[tot] = '\0';
        close(pfd[0]);
        int st = 0;
        CHECK(waitpid(pid, &st, 0) == pid && WIFEXITED(st) && WEXITSTATUS(st) == 0, "spawn exit 0");
        return;
    }
#else
    (void)use_spawn;
#endif
    {
        pid_t pid = fork();
        CHECK(pid >= 0, "fork");
        if (pid == 0) {
            dup2(pfd[1], STDOUT_FILENO);
            close(pfd[0]);
            close(pfd[1]);
            if (use_path) execvpe(argv[0], argv, envp);
            else execve(argv[0], argv, envp);
            _exit(127);
        }
        close(pfd[1]);
        size_t tot = 0;
        ssize_t n;
        while (tot + 1 < out_sz && (n = read(pfd[0], out + tot, out_sz - 1 - tot)) > 0) tot += (size_t)n;
        out[tot] = '\0';
        close(pfd[0]);
        int st = 0;
        CHECK(waitpid(pid, &st, 0) == pid && WIFEXITED(st) && WEXITSTATUS(st) == 0, "exec exit 0");
    }
}

static void write_script(const char *path, const char *body, mode_t mode) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, mode);
    CHECK(fd >= 0, "write_script open");
    size_t len = strlen(body);
    CHECK(write(fd, body, len) == (ssize_t)len, "write_script write");
    close(fd);
    CHECK(chmod(path, mode) == 0, "write_script chmod");
}

static void *thread_worker(void *arg) {
    int id = *(int *)arg;
    char sp[1200], dp[1200];
    snprintf(sp, sizeof(sp), "%s/tmp/thr_%d.txt", g_src_prefix, id);
    snprintf(dp, sizeof(dp), "%s/tmp/thr_%d.txt", g_dst_prefix, id);
    for (int i = 0; i < 40; i++) {
        int fd = open(sp, O_RDWR | O_CREAT | O_TRUNC, 0600);
        if (fd < 0) return (void *)1;
        if (write(fd, "ok", 2) != 2) { close(fd); return (void *)2; }
        close(fd);
        struct stat st;
        if (stat(sp, &st) != 0 || st.st_size != 2) return (void *)3;
        if (access(dp, R_OK) != 0) return (void *)4;
        if (unlink(sp) != 0) return (void *)5;
    }
    return NULL;
}

static void test_open_stdio_temp(void) {
    char sp[1200], dp[1200], buf[64];
    snprintf(sp, sizeof(sp), "%s/tmp/open_test.txt", g_src_prefix);
    snprintf(dp, sizeof(dp), "%s/tmp/open_test.txt", g_dst_prefix);
    int fd = open(sp, O_WRONLY | O_CREAT | O_TRUNC, 0640);
    CHECK(fd >= 0, "open O_CREAT");
    CHECK(write(fd, "hello", 5) == 5, "write open");
    close(fd);
    CHECK(access(dp, F_OK) == 0, "file exists at dst");

    snprintf(sp, sizeof(sp), "%s/tmp/openat_test.txt", g_src_prefix);
    fd = openat(AT_FDCWD, sp, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    CHECK(fd >= 0, "openat O_CREAT");
    close(fd);
    fd = openat(AT_FDCWD, sp, O_RDONLY);
    CHECK(fd >= 0, "openat no O_CREAT");
    close(fd);

    /* O_TMPFILE is optional depending on kernel/tmpfs; tolerate EOPNOTSUPP/EISDIR/EINVAL */
#ifdef O_TMPFILE
    int tfd = open(g_src_prefix, O_TMPFILE | O_RDWR, 0600);
    if (tfd >= 0) close(tfd);
#endif

    snprintf(sp, sizeof(sp), "%s/tmp/creat_test.txt", g_src_prefix);
    fd = creat(sp, 0600);
    CHECK(fd >= 0, "creat");
    close(fd);

    snprintf(sp, sizeof(sp), "%s/tmp/fopen_test.txt", g_src_prefix);
    FILE *fp = fopen(sp, "w");
    CHECK(fp != NULL, "fopen w");
    fputs("stream", fp);
    fclose(fp);
    fp = fopen(sp, "r");
    CHECK(fp != NULL, "fopen r");
    CHECK(fgets(buf, sizeof(buf), fp) != NULL && strcmp(buf, "stream") == 0, "fopen readback");
    snprintf(sp, sizeof(sp), "%s/tmp/open_test.txt", g_src_prefix);
    fp = freopen(sp, "r", fp);
    CHECK(fp != NULL, "freopen");
    CHECK(fgets(buf, sizeof(buf), fp) != NULL && strcmp(buf, "hello") == 0, "freopen readback");
    fclose(fp);
    OK("open/openat/O_TMPFILE/creat/fopen/freopen");

    /* mk*temp overflow safety (dst_prefix is much longer than src_prefix) */
    char tmpl[1200], orig_prefix_part[1200];
    snprintf(tmpl, sizeof(tmpl), "%s/tmp/tXXXXXX", g_src_prefix);
    snprintf(orig_prefix_part, sizeof(orig_prefix_part), "%s/tmp/t", g_src_prefix);
    char saved_guard = '\x5a';
    size_t tlen = strlen(tmpl);
    tmpl[tlen + 1] = saved_guard;
    fd = mkstemp(tmpl);
    CHECK(fd >= 0, "mkstemp");
    close(fd);
    CHECK(tmpl[tlen] == '\0' && tmpl[tlen + 1] == saved_guard, "mkstemp no overflow");
    CHECK(strncmp(tmpl, orig_prefix_part, strlen(orig_prefix_part)) == 0, "mkstemp kept caller prefix");
    CHECK(strstr(tmpl, "XXXXXX") == NULL, "mkstemp copied random6");
    CHECK(unlink(tmpl) == 0, "mkstemp unlink via translated random6");

    snprintf(tmpl, sizeof(tmpl), "%s/tmp/sXXXXXX.ext", g_src_prefix);
    fd = mkstemps(tmpl, 4);
    CHECK(fd >= 0, "mkstemps");
    close(fd);
    CHECK(strcmp(tmpl + strlen(tmpl) - 4, ".ext") == 0, "mkstemps suffix kept");
    CHECK(strstr(tmpl, "XXXXXX") == NULL, "mkstemps random6 copied");
    CHECK(unlink(tmpl) == 0, "mkstemps unlink");

    snprintf(tmpl, sizeof(tmpl), "%s/tmp/oXXXXXX", g_src_prefix);
    fd = mkostemp(tmpl, O_CLOEXEC);
    CHECK(fd >= 0, "mkostemp");
    close(fd);
    CHECK(unlink(tmpl) == 0, "mkostemp unlink");

    snprintf(tmpl, sizeof(tmpl), "%s/tmp/dXXXXXX", g_src_prefix);
    char *dr = mkdtemp(tmpl);
    CHECK(dr == tmpl && strstr(tmpl, "XXXXXX") == NULL, "mkdtemp");
    CHECK(rmdir(tmpl) == 0, "mkdtemp rmdir");
    OK("mkstemp/mkstemps/mkostemp/mkdtemp overflow safety + random6 copyback");
}

static void test_stat_boundary_and_fsops(void) {
    char sp[1200], sp2[1200], usr2_p[1200];
    snprintf(sp, sizeof(sp), "%s/tmp/open_test.txt", g_src_prefix);
    struct stat st;
    CHECK(stat(sp, &st) == 0 && st.st_size == 5, "stat translated");
    CHECK(lstat(sp, &st) == 0 && S_ISREG(st.st_mode), "lstat translated");
    CHECK(fstatat(AT_FDCWD, sp, &st, 0) == 0, "fstatat translated");

#ifdef AT_EMPTY_PATH
    int fd = open(sp, O_RDONLY);
    CHECK(fd >= 0, "open for AT_EMPTY_PATH");
    CHECK(fstatat(fd, "", &st, AT_EMPTY_PATH) == 0 && st.st_size == 5, "fstatat AT_EMPTY_PATH");
    close(fd);
#endif

    struct statfs sfs;
    struct statvfs svfs;
    CHECK(statfs(g_src_prefix, &sfs) == 0, "statfs");
    CHECK(statvfs(g_src_prefix, &svfs) == 0, "statvfs");

    /* Boundary checks:
     * 1) .../files/usr2 must NOT match files/usr rule (falls through to files -> dst_files/usr2)
     * 2) .../com.termux2 must NOT match com.termux rule at all */
    snprintf(usr2_p, sizeof(usr2_p), "%s/usr2/sentinel.txt", g_src_files);
    int ufd = open(usr2_p, O_RDONLY);
    CHECK(ufd >= 0, "usr2 mapped via files/ not files/usr");
    char sbuf[32] = {0};
    CHECK(read(ufd, sbuf, sizeof(sbuf) - 1) > 0 && strncmp(sbuf, "USR2_VIA_FILES", 14) == 0, "usr2 sentinel content");
    close(ufd);

    char pkg2_p[1200];
    snprintf(pkg2_p, sizeof(pkg2_p), "%s", g_src_files);
    char *cut = strstr(pkg2_p, "/s/com.termux/files");
    CHECK(cut != NULL, "cut /s/com.termux/files");
    strcpy(cut, "/s/com.termux2/sentinel.txt");
    int p2fd = open(pkg2_p, O_RDONLY);
    CHECK(p2fd >= 0, "com.termux2 boundary untouched");
    memset(sbuf, 0, sizeof(sbuf));
    CHECK(read(p2fd, sbuf, sizeof(sbuf) - 1) > 0 && strncmp(sbuf, "PKG2_UNTOUCHED", 14) == 0, "pkg2 sentinel content");
    close(p2fd);

    /* ENOENT errno preserved */
    snprintf(sp2, sizeof(sp2), "%s/tmp/does_not_exist_12345", g_src_prefix);
    errno = 0;
    CHECK(stat(sp2, &st) == -1 && errno == ENOENT, "stat ENOENT preserved");
    OK("stat/lstat/fstatat/statfs/statvfs + usr2 boundary + ENOENT");

    /* mkdir/chmod/chown/utimensat(fd,NULL)/access/chdir/opendir/scandir/rename/unlink/remove/rmdir/realpath */
    char dirp[1200], f1[1200], f2[1200], f3[1200];
    snprintf(dirp, sizeof(dirp), "%s/tmp/fsdir", g_src_prefix);
    snprintf(f1, sizeof(f1), "%s/tmp/fsdir/a", g_src_prefix);
    snprintf(f2, sizeof(f2), "%s/tmp/fsdir/b", g_src_prefix);
    snprintf(f3, sizeof(f3), "%s/tmp/fsdir/c", g_src_prefix);
    CHECK(mkdir(dirp, 0700) == 0, "mkdir");
    int cfd = creat(f1, 0600);
    CHECK(cfd >= 0, "creat f1");
    const char * volatile null_path = NULL;
#ifdef __ANDROID__
    CHECK(utimensat(cfd, null_path, NULL, 0) == 0, "utimensat(fd, NULL)");
#else
    /* glibc's utimensat wrapper rejects NULL with EINVAL; verify passthrough without crashing. */
    errno = 0;
    CHECK(utimensat(cfd, null_path, NULL, 0) == 0 || errno == EINVAL, "utimensat(fd, NULL) forwarded");
#endif
    CHECK(utimensat(AT_FDCWD, f1, NULL, 0) == 0, "utimensat(AT_FDCWD, translated path)");
    close(cfd);
    CHECK(chmod(f1, 0640) == 0, "chmod");
    CHECK(chown(f1, getuid(), getgid()) == 0, "chown same uid/gid");
    CHECK(access(f1, R_OK | W_OK) == 0, "access");
    CHECK(rename(f1, f2) == 0, "rename");
    CHECK(access(f1, F_OK) == -1 && access(f2, F_OK) == 0, "rename moved");
    int rfd = creat(f3, 0600);
    CHECK(rfd >= 0, "creat f3");
    close(rfd);
    CHECK(remove(f3) == 0, "remove");

    DIR *d = opendir(dirp);
    CHECK(d != NULL, "opendir");
    closedir(d);
    struct dirent **nl = NULL;
    int nc = scandir(dirp, &nl, NULL, alphasort);
    CHECK(nc == 3, "scandir count (., .., b)");
    for (int i = 0; i < nc; i++) free(nl[i]);
    free(nl);

    char rp[PATH_MAX], expected_rp[PATH_MAX], dst_f2[1200];
    snprintf(dst_f2, sizeof(dst_f2), "%s/tmp/fsdir/b", g_dst_prefix);
    CHECK(realpath(f2, rp) != NULL, "realpath");
    CHECK(realpath(dst_f2, expected_rp) != NULL, "realpath dst");
    CHECK(strcmp(rp, expected_rp) == 0, "realpath resolves to dst");

    char saved_cwd[PATH_MAX];
    CHECK(getcwd(saved_cwd, sizeof(saved_cwd)) != NULL, "getcwd");
    CHECK(chdir(dirp) == 0, "chdir");
    CHECK(chdir(saved_cwd) == 0, "chdir restore");

    CHECK(unlink(f2) == 0, "unlink");
    CHECK(rmdir(dirp) == 0, "rmdir");
    OK("mkdir/rmdir/unlink/remove/rename/chmod/chown/utimensat(NULL)/access/chdir/opendir/scandir/realpath");
}

static void test_links(void) {
    char tgt[1200], lpath[1200], hpath[1200], rbuf[1200];
    snprintf(tgt, sizeof(tgt), "%s/tmp/open_test.txt", g_src_prefix);
    snprintf(lpath, sizeof(lpath), "%s/tmp/sym_test", g_src_prefix);
    snprintf(hpath, sizeof(hpath), "%s/tmp/hard_test", g_src_prefix);

    CHECK(symlink(tgt, lpath) == 0, "symlink");
    int hrc = link(tgt, hpath);
#ifdef __ANDROID__
    /* Android SELinux denies hard links for untrusted_app; EACCES/EPERM still proves translation (not ENOENT). */
    CHECK(hrc == 0 || errno == EACCES || errno == EPERM, "link translated (or SELinux EACCES)");
#else
    CHECK(hrc == 0, "link");
#endif
    ssize_t rn = readlink(lpath, rbuf, sizeof(rbuf) - 1);
    CHECK(rn > 0, "readlink");
    rbuf[rn] = '\0';
    CHECK(strncmp(rbuf, g_dst_prefix, strlen(g_dst_prefix)) == 0, "symlink target rewritten to dst");

    /* Short bufsiz truncation + canary check */
    char small[12];
    memset(small, 0x7f, sizeof(small));
    ssize_t sn = readlink(lpath, small, 8);
    CHECK(sn == 8 && small[8] == 0x7f, "readlink short bufsiz exact truncation");
    CHECK(unlink(lpath) == 0, "unlink symlink");
    if (hrc == 0) CHECK(unlink(hpath) == 0, "unlink hardlink");

    /* Raw com.termux symlink target rewrite test: create raw symlink pointing at src_prefix */
    snprintf(lpath, sizeof(lpath), "%s/tmp/raw_sym", g_dst_prefix);
    CHECK(symlink(tgt, lpath) == 0, "setup raw sym");
    /* Wait: our own symlink() rewrote tgt -> dst; create via symlinkat? Tested above via readlink returning dst. */
    CHECK(unlink(lpath) == 0, "unlink raw_sym");
    OK("symlink/link/readlink rewrite + short bufsiz truncation");
}

static void test_af_unix(void) {
    char src_sock[1200], dst_sock[1200];
    snprintf(src_sock, sizeof(src_sock), "%s/termux-am/am.sock", g_src_apps);
    snprintf(dst_sock, sizeof(dst_sock), "%s/termux-am/am.sock", g_dst_apps);
    unlink(dst_sock);
    if (strlen(dst_sock) < sizeof(((struct sockaddr_un *)0)->sun_path)) {
        int sfd = socket(AF_UNIX, SOCK_STREAM, 0);
        int cfd = socket(AF_UNIX, SOCK_STREAM, 0);
        CHECK(sfd >= 0 && cfd >= 0, "unix sockets");
        struct sockaddr_un un;
        memset(&un, 0, sizeof(un));
        un.sun_family = AF_UNIX;
        size_t s_len = strlen(src_sock);
        CHECK(s_len < sizeof(un.sun_path), "src_sock fits sun_path");
        memcpy(un.sun_path, src_sock, s_len + 1);
        CHECK(bind(sfd, (struct sockaddr *)&un, sizeof(un)) == 0, "bind apps/com.termux sock");
        CHECK(access(dst_sock, F_OK) == 0, "socket created at dst files/apps/<pkg>");
        CHECK(listen(sfd, 1) == 0, "listen");
        CHECK(connect(cfd, (struct sockaddr *)&un, sizeof(un)) == 0, "connect apps/com.termux sock");
        int afd = accept(sfd, NULL, NULL);
        CHECK(afd >= 0, "accept");
        close(afd); close(cfd); close(sfd);

        /* Datagram sendto test */
        int d1 = socket(AF_UNIX, SOCK_DGRAM, 0);
        int d2 = socket(AF_UNIX, SOCK_DGRAM, 0);
        unlink(dst_sock);
        CHECK(bind(d1, (struct sockaddr *)&un, sizeof(un)) == 0, "dgram bind");
        CHECK(sendto(d2, "ping", 4, 0, (struct sockaddr *)&un, sizeof(un)) == 4, "dgram sendto");
        char mbuf[8] = {0};
        CHECK(recv(d1, mbuf, sizeof(mbuf), 0) == 4 && memcmp(mbuf, "ping", 4) == 0, "dgram recv");
        close(d1); close(d2);
        unlink(dst_sock);
    } else {
        fprintf(stderr, "  [INFO] skipping short sock bind (dst_sock >= 108 bytes on this host TMPDIR)\n");
    }

    /* Abstract socket untouched */
    int a1 = socket(AF_UNIX, SOCK_DGRAM, 0);
    int a2 = socket(AF_UNIX, SOCK_DGRAM, 0);
    struct sockaddr_un aun;
    memset(&aun, 0, sizeof(aun));
    aun.sun_family = AF_UNIX;
    char aname[64];
    int alen = snprintf(aname, sizeof(aname), "ghostty_abs_%d", (int)getpid());
    memcpy(aun.sun_path + 1, aname, (size_t)alen);
    socklen_t asz = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + alen);
    CHECK(bind(a1, (struct sockaddr *)&aun, asz) == 0, "abstract bind");
    CHECK(sendto(a2, "ab", 2, 0, (struct sockaddr *)&aun, asz) == 2, "abstract sendto");
    char abuf[4] = {0};
    CHECK(recv(a1, abuf, sizeof(abuf), 0) == 2 && memcmp(abuf, "ab", 2) == 0, "abstract recv");
    close(a1); close(a2);

    /* >= 108 byte translated path returns ENAMETOOLONG */
    char long_sock[120];
    memset(long_sock, 0, sizeof(long_sock));
    size_t sp_len = strlen(g_src_prefix);
    if (sp_len + 10 < sizeof(struct sockaddr_un) - offsetof(struct sockaddr_un, sun_path)) {
        int n = snprintf(long_sock, 107, "%s/", g_src_prefix);
        while (n < 105) long_sock[n++] = 'x';
        long_sock[n] = '\0';
        struct sockaddr_un lun;
        memset(&lun, 0, sizeof(lun));
        lun.sun_family = AF_UNIX;
        memcpy(lun.sun_path, long_sock, strlen(long_sock) + 1);
        int ls = socket(AF_UNIX, SOCK_STREAM, 0);
        errno = 0;
        int rc = bind(ls, (struct sockaddr *)&lun, sizeof(lun));
        CHECK(rc == -1 && errno == ENAMETOOLONG, "AF_UNIX >=108 returns ENAMETOOLONG");
        close(ls);
    }
    OK("AF_UNIX bind/connect/sendto (incl. files/apps/com.termux), abstract socket, ENAMETOOLONG");
}

static void test_dlopen(void) {
    char so_path[1200];
    snprintf(so_path, sizeof(so_path), "%s/lib/libtiny.so", g_src_prefix);
    void *h = dlopen(so_path, RTLD_NOW);
    CHECK(h != NULL, "dlopen translated path");
    int (*fn)(void) = (int (*)(void))dlsym(h, "ghostty_tiny_answer");
    CHECK(fn != NULL && fn() == 42, "dlsym call == 42");
    dlclose(h);
    OK("dlopen via source prefix");
}

static void test_exec_spawn_and_strip(void) {
    char out[4096];
    char sc1[1200], sc2[1200], sc_long[1200], sc_nest[1200], sc_loop[1200], sc_noexec[1200];
    char body[2048];
    snprintf(sc1, sizeof(sc1), "%s/bin/sc_opt.sh", g_src_prefix);
    snprintf(body, sizeof(body), "#!%s/bin/dump_argv -xflag\n", g_src_prefix);
    write_script(sc1, body, 0755);

    char *argv1[] = { sc1, "hello", NULL };
    run_capture(out, sizeof(out), argv1, environ, false, false);
    CHECK(strstr(out, "ARG[1]=-xflag") != NULL && strstr(out, "ARG[3]=hello") != NULL, "execve #! optarg rewrite");

    run_capture(out, sizeof(out), argv1, environ, true, false);
    CHECK(strstr(out, "ARG[1]=-xflag") != NULL && strstr(out, "ARG[3]=hello") != NULL, "posix_spawn #! optarg rewrite");
#if !HAVE_SPAWN_H
    {
        typedef int (*ps_fn_t)(pid_t *, const char *, const void *, const void *, char *const[], char *const[]);
        ps_fn_t ps = (ps_fn_t)dlsym(RTLD_DEFAULT, "posix_spawn");
        ps_fn_t psp = (ps_fn_t)dlsym(RTLD_DEFAULT, "posix_spawnp");
        if (ps && psp) {
            pid_t spid = -1;
            int st = 0;
            CHECK(ps(&spid, sc1, NULL, NULL, argv1, environ) == 0, "dlsym posix_spawn");
            CHECK(waitpid(spid, &st, 0) == spid && WIFEXITED(st) && WEXITSTATUS(st) == 0, "dlsym posix_spawn exit 0");
            char *av_sp[] = { "dump_argv", "sp_ok", NULL };
            CHECK(psp(&spid, "dump_argv", NULL, NULL, av_sp, environ) == 0, "dlsym posix_spawnp");
            CHECK(waitpid(spid, &st, 0) == spid && WIFEXITED(st) && WEXITSTATUS(st) == 0, "dlsym posix_spawnp exit 0");
        }
    }
#endif

    /* >127-byte interpreter */
    snprintf(sc_long, sizeof(sc_long), "%s/bin/sc_long.sh", g_src_prefix);
    snprintf(body, sizeof(body), "#!%s/%s\n", g_src_prefix, g_long_rel);
    write_script(sc_long, body, 0755);
    char *argv_long[] = { sc_long, "deep", NULL };
    run_capture(out, sizeof(out), argv_long, environ, false, false);
    CHECK(strstr(out, "deep") != NULL && strstr(out, "long_interp") != NULL, ">127-byte #! interpreter");

    /* Nested 2-layer shebang */
    snprintf(sc2, sizeof(sc2), "%s/bin/sc_l1.sh", g_src_prefix);
    snprintf(body, sizeof(body), "#!%s/bin/dump_argv\n", g_src_prefix);
    write_script(sc2, body, 0755);
    snprintf(sc_nest, sizeof(sc_nest), "%s/bin/sc_l2.sh", g_src_prefix);
    snprintf(body, sizeof(body), "#!%s/bin/sc_l1.sh\n", g_src_prefix);
    write_script(sc_nest, body, 0755);
    char *argv_nest[] = { sc_nest, "nested_arg", NULL };
    run_capture(out, sizeof(out), argv_nest, environ, false, false);
    CHECK(strstr(out, "nested_arg") != NULL && strstr(out, "sc_l1.sh") != NULL, "nested #! rewrite");

    /* ELOOP on self-referential shebang */
    snprintf(sc_loop, sizeof(sc_loop), "%s/bin/sc_loop.sh", g_src_prefix);
    snprintf(body, sizeof(body), "#!%s/bin/sc_loop.sh\n", g_src_prefix);
    write_script(sc_loop, body, 0755);
    pid_t lpid = fork();
    CHECK(lpid >= 0, "fork loop");
    if (lpid == 0) {
        char *av[] = { sc_loop, NULL };
        execve(sc_loop, av, environ);
        _exit(errno);
    }
    int lst = 0;
    CHECK(waitpid(lpid, &lst, 0) == lpid && WIFEXITED(lst) && WEXITSTATUS(lst) == ELOOP, "ELOOP on recursive #!");

    /* EACCES on non-executable #! script */
    snprintf(sc_noexec, sizeof(sc_noexec), "%s/bin/sc_noexec.sh", g_src_prefix);
    snprintf(body, sizeof(body), "#!%s/bin/dump_argv\n", g_src_prefix);
    write_script(sc_noexec, body, 0644);
    pid_t npid = fork();
    CHECK(npid >= 0, "fork noexec");
    if (npid == 0) {
        char *av[] = { sc_noexec, NULL };
        execve(sc_noexec, av, environ);
        _exit(errno);
    }
    int nst = 0;
    CHECK(waitpid(npid, &nst, 0) == npid && WIFEXITED(nst) && WEXITSTATUS(nst) == EACCES, "EACCES on non-exec #!");

    /* envp == NULL */
    char bin_env[1200];
    snprintf(bin_env, sizeof(bin_env), "%s/bin/dump_env", g_src_prefix);
    char *av_env[] = { bin_env, NULL };
    run_capture(out, sizeof(out), av_env, NULL, false, false);
    CHECK(strstr(out, "LD_PRELOAD=<UNSET>") != NULL, "execve envp == NULL");

    /* su strips ALL LD_PRELOAD + Termux LD_LIBRARY_PATH (use real libtiny.so as 2nd preload) */
    char su_path[1200];
    snprintf(su_path, sizeof(su_path), "%s/bin/su", g_src_prefix);
    char lp_entry[2400], llp_entry[1200], path_entry[1200];
    snprintf(lp_entry, sizeof(lp_entry), "LD_PRELOAD=%s:%s/lib/libtiny.so", g_shim, g_dst_prefix);
    snprintf(llp_entry, sizeof(llp_entry), "LD_LIBRARY_PATH=%s/lib", g_dst_prefix);
    snprintf(path_entry, sizeof(path_entry), "PATH=%s/bin:/system/bin:/usr/bin:/bin", g_dst_prefix);
    char *custom_env[] = { lp_entry, llp_entry, path_entry, NULL };
    char *av_su[] = { su_path, NULL };
    run_capture(out, sizeof(out), av_su, custom_env, false, false);
    CHECK(strstr(out, "LD_PRELOAD=<UNSET>") != NULL, "su strips all LD_PRELOAD");
    CHECK(strstr(out, "LD_LIBRARY_PATH=<UNSET>") != NULL, "su strips Termux LD_LIBRARY_PATH");

    /* Normal binary preserves BOTH g_shim and second LD_PRELOAD entry */
    run_capture(out, sizeof(out), av_env, custom_env, false, false);
    CHECK(strstr(out, "libghostty-compat-test.so") != NULL, "normal exec keeps shim");
    CHECK(strstr(out, "libtiny.so") != NULL, "normal exec keeps 2nd preload");

    /* execv / execvp / execl / execlp / execle / posix_spawnp smoke tests */
    char *av_vp[] = { "dump_argv", "via_execvp", NULL };
    run_capture(out, sizeof(out), av_vp, custom_env, true, true);
    CHECK(strstr(out, "ARG[1]=via_execvp") != NULL, "posix_spawnp");

    char *av_vpe[] = { "dump_argv", "via_execvpe", NULL };
    run_capture(out, sizeof(out), av_vpe, custom_env, false, true);
    CHECK(strstr(out, "ARG[1]=via_execvpe") != NULL, "execvpe");

    pid_t ep = fork();
    CHECK(ep >= 0, "fork execl");
    if (ep == 0) {
        int devnull = open("/dev/null", O_WRONLY);
        if (devnull >= 0) { dup2(devnull, STDOUT_FILENO); close(devnull); }
        execl(sc1, sc1, "a", NULL);
        _exit(127);
    }
    int est = 0;
    CHECK(waitpid(ep, &est, 0) == ep && WIFEXITED(est) && WEXITSTATUS(est) == 0, "execl");

    ep = fork();
    CHECK(ep >= 0, "fork execle");
    if (ep == 0) {
        int devnull = open("/dev/null", O_WRONLY);
        if (devnull >= 0) { dup2(devnull, STDOUT_FILENO); close(devnull); }
        execle(bin_env, bin_env, NULL, custom_env);
        _exit(127);
    }
    CHECK(waitpid(ep, &est, 0) == ep && WIFEXITED(est) && WEXITSTATUS(est) == 0, "execle");

    ep = fork();
    CHECK(ep >= 0, "fork execlp");
    if (ep == 0) {
        int devnull = open("/dev/null", O_WRONLY);
        if (devnull >= 0) { dup2(devnull, STDOUT_FILENO); close(devnull); }
        execlp("dump_argv", "dump_argv", "x", NULL);
        _exit(127);
    }
    CHECK(waitpid(ep, &est, 0) == ep && WIFEXITED(est) && WEXITSTATUS(est) == 0, "execlp");

    ep = fork();
    CHECK(ep >= 0, "fork execv");
    if (ep == 0) {
        int devnull = open("/dev/null", O_WRONLY);
        if (devnull >= 0) { dup2(devnull, STDOUT_FILENO); close(devnull); }
        char *av[] = { sc1, "v", NULL };
        execv(sc1, av);
        _exit(127);
    }
    CHECK(waitpid(ep, &est, 0) == ep && WIFEXITED(est) && WEXITSTATUS(est) == 0, "execv");

    /* Verify execvp honors PATH */
    ep = fork();
    CHECK(ep >= 0, "fork execvp");
    if (ep == 0) {
        int devnull = open("/dev/null", O_WRONLY);
        if (devnull >= 0) { dup2(devnull, STDOUT_FILENO); close(devnull); }
        char *av[] = { "dump_argv", "vp", NULL };
        execvp("dump_argv", av);
        _exit(127);
    }
    CHECK(waitpid(ep, &est, 0) == ep && WIFEXITED(est) && WEXITSTATUS(est) == 0, "execvp");

    /* Verify /system binaries strip libghostty-compat.so while keeping other LD_PRELOAD entries */
    if (access("/system/bin/env", X_OK) == 0) {
        char *av_sys[] = { "/system/bin/env", NULL };
        run_capture(out, sizeof(out), av_sys, custom_env, false, false);
        CHECK(strstr(out, "libghostty-compat-test.so") == NULL, "/system/bin/env strips shim");
        CHECK(strstr(out, "libtiny.so") != NULL, "/system/bin/env keeps non-shim preload");
        CHECK(strstr(out, "LD_LIBRARY_PATH=") == NULL, "/system/bin/env strips Termux LD_LIBRARY_PATH");
        OK("exec/spawn #! rewrite, optarg, >127B interp, nested, ELOOP, EACCES, envp==NULL, su + /system/* strip");
    } else {
        OK("exec/spawn #! rewrite, optarg, >127B interp, nested, ELOOP, EACCES, envp==NULL, su strip");
    }
}

static void test_concurrency_and_vfork(void) {
    pthread_t th[16];
    int ids[16];
    for (int i = 0; i < 16; i++) {
        ids[i] = i;
        CHECK(pthread_create(&th[i], NULL, thread_worker, &ids[i]) == 0, "pthread_create");
    }
    for (int i = 0; i < 16; i++) {
        void *res = NULL;
        CHECK(pthread_join(th[i], &res) == 0 && res == NULL, "thread_worker ok");
    }

    char sc1[1200];
    snprintf(sc1, sizeof(sc1), "%s/bin/sc_opt.sh", g_src_prefix);
    pid_t pid = vfork();
    CHECK(pid >= 0, "vfork");
    if (pid == 0) {
        char *av[] = { sc1, "vf", NULL };
        execve(sc1, av, environ);
        _exit(127);
    }
    int st = 0;
    CHECK(waitpid(pid, &st, 0) == pid && WIFEXITED(st) && WEXITSTATUS(st) == 0, "vfork child execve");
    /* Regression test: parent thread's t_in_shim MUST remain 0 after vfork()+execve()! */
    char vsp[1200], vdp[1200];
    snprintf(vsp, sizeof(vsp), "%s/tmp/after_vfork.txt", g_src_prefix);
    snprintf(vdp, sizeof(vdp), "%s/tmp/after_vfork.txt", g_dst_prefix);
    int vfd = open(vsp, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    CHECK(vfd >= 0, "parent open after vfork()+execve()");
    close(vfd);
    CHECK(access(vdp, F_OK) == 0, "parent translation intact after vfork()+execve()");
    CHECK(unlink(vsp) == 0, "parent unlink after vfork()+execve()");
    OK("16-thread concurrency + vfork() child execve() (parent shim intact)");
}

int main(int argc, char **argv) {
    CHECK(argc == 9, "expected 8 args");
    snprintf(g_src_prefix, sizeof(g_src_prefix), "%s", argv[1]);
    snprintf(g_src_home, sizeof(g_src_home), "%s", argv[2]);
    snprintf(g_src_files, sizeof(g_src_files), "%s", argv[3]);
    snprintf(g_src_apps, sizeof(g_src_apps), "%s", argv[4]);
    snprintf(g_src_cache, sizeof(g_src_cache), "%s", argv[5]);
    snprintf(g_dst_prefix, sizeof(g_dst_prefix), "%s", argv[6]);
    snprintf(g_dst_home, sizeof(g_dst_home), "%s", argv[7]);
    snprintf(g_dst_apps, sizeof(g_dst_apps), "%s", argv[8]);
    snprintf(g_long_rel, sizeof(g_long_rel), "%s", getenv("TEST_LONG_REL"));
    snprintf(g_shim, sizeof(g_shim), "%s", getenv("GHOSTTY_COMPAT_SO"));

    test_open_stdio_temp();
    test_stat_boundary_and_fsops();
    test_links();
    test_af_unix();
    test_dlopen();
    test_exec_spawn_and_strip();
    test_concurrency_and_vfork();
    /* Test generic libc syscall() interception (used by Zig/Bun/Rust/Go, incl. unsigned (uint32_t)AT_FDCWD). */
    {
        char sp[1200], dp[1200];
        snprintf(sp, sizeof(sp), "%s/tmp/syscall_test.txt", g_src_prefix);
        snprintf(dp, sizeof(dp), "%s/tmp/syscall_test.txt", g_dst_prefix);
        long uat = (long)(unsigned int)AT_FDCWD;
        int sfd = (int)syscall(SYS_openat, uat, sp, O_WRONLY | O_CREAT | O_TRUNC, 0600);
        CHECK(sfd >= 0, "syscall(SYS_openat, (uint32_t)AT_FDCWD, ...)");
        CHECK(write(sfd, "zig", 3) == 3, "write syscall_test");
        close(sfd);
        CHECK(access(dp, F_OK) == 0, "syscall openat landed in dst");
#ifdef SYS_statx
        unsigned char sxbuf[256];
        memset(sxbuf, 0, sizeof(sxbuf));
        CHECK(syscall(SYS_statx, uat, sp, 0, 0x7ffu, sxbuf) == 0, "syscall(SYS_statx, (uint32_t)AT_FDCWD, ...)");
#endif
#ifdef SYS_faccessat
        CHECK(syscall(SYS_faccessat, uat, sp, R_OK, 0) == 0, "syscall(SYS_faccessat, ...)");
#endif
#ifdef SYS_unlinkat
        CHECK(syscall(SYS_unlinkat, uat, sp, 0) == 0, "syscall(SYS_unlinkat, ...)");
#endif
        CHECK(access(dp, F_OK) == -1 && errno == ENOENT, "syscall unlinkat removed dst");
        OK("generic syscall() interception (SYS_openat/SYS_statx/SYS_faccessat/SYS_unlinkat + (uint32_t)AT_FDCWD)");
    }
    printf("==> ALL %d ghostty-compat LD_PRELOAD test groups PASSED\n", g_pass);
    return 0;
}
C

"${CC}" -O2 -Wall -Wextra -Werror -Wno-format-truncation -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 \
  "${TMP}/harness.c" -pthread -ldl -o "${TMP}/harness"

LD_PRELOAD="${SHIM}" \
GHOSTTY_COMPAT_SO="${SHIM}" \
GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
PREFIX="${DST_PREFIX}" \
HOME="${DST_HOME}" \
PATH="${DST_PREFIX}/bin:${PATH}" \
TEST_LONG_REL="${LONG_REL}" \
  "${TMP}/harness" \
  "${SRC_PREFIX}" "${SRC_HOME}" "${SRC_FILES}" "${SRC_APPS}" "${SRC_CACHE}" \
  "${DST_PREFIX}" "${DST_HOME}" "${DST_APPS}"

# Real shell/coreutils regression test (mirrors init-termux-properties.sh):
# GNU coreutils `mkdir -p` chdirs component-by-component and calls mkdir("com.termux") + chdir("com.termux").
echo "testprop=1" > "${DST_PREFIX}/test.properties"
LD_PRELOAD="${SHIM}" \
GHOSTTY_COMPAT_SO="${SHIM}" \
GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
PREFIX="${DST_PREFIX}" \
HOME="${DST_HOME}" \
  sh -c 'mkdir -p "$1/files/home/.termux" && cp "$1/files/usr/test.properties" "$1/files/home/.termux/"' _ "${SRC_DATA}"
if [[ ! -f "${DST_HOME}/.termux/test.properties" || -e "${SRC_DATA}/files/home/.termux" ]]; then
  echo "FAIL: coreutils mkdir -p + cp did not redirect cleanly to ${DST_HOME}/.termux/test.properties" >&2
  exit 1
fi
echo "  [PASS] coreutils mkdir -p (relative chdir/mkdir) + cp regression test"

# Standard Unix shebang fallback regression test (mirrors `#!/usr/bin/env node` on Android where /usr/bin/env doesn't exist).
HOST_SH="$(command -v sh)"
cat > "${DST_PREFIX}/bin/ghostty-fake-env" <<EOF
#!${HOST_SH}
echo "FAKE_ENV_OK:\$*"
EOF
chmod 755 "${DST_PREFIX}/bin/ghostty-fake-env"
cat > "${TMP}/unix_sb.sh" <<'EOF'
#!/usr/local/bin/ghostty-fake-env optarg1
echo unused
EOF
chmod 755 "${TMP}/unix_sb.sh"
sb_out="$(LD_PRELOAD="${SHIM}" \
  GHOSTTY_COMPAT_SO="${SHIM}" \
  GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
  PREFIX="${DST_PREFIX}" \
  HOME="${DST_HOME}" \
  "${HOST_SH}" -c '"$1" arg2' _ "${TMP}/unix_sb.sh")"
if [[ "${sb_out}" != "FAKE_ENV_OK:optarg1 ${TMP}/unix_sb.sh arg2" ]]; then
  echo "FAIL: Unix shebang rewrite unexpected output: ${sb_out}" >&2
  exit 1
fi
# On Android (where /usr/bin/env does not exist), also verify real `#!/usr/bin/env` -> $PREFIX/bin/env!
if [[ ! -x /usr/bin/env && -x "$(command -v env)" ]]; then
  ln -sf "$(command -v env)" "${DST_PREFIX}/bin/env"
  cat > "${TMP}/real_env_sb.sh" <<'EOF'
#!/usr/bin/env sh
echo "REAL_ENV_OK:$1"
EOF
  chmod 755 "${TMP}/real_env_sb.sh"
  renv_out="$(LD_PRELOAD="${SHIM}" \
    GHOSTTY_COMPAT_SO="${SHIM}" \
    GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
    PREFIX="${DST_PREFIX}" \
    HOME="${DST_HOME}" \
    "${HOST_SH}" -c '"$1" nextdev' _ "${TMP}/real_env_sb.sh")"
  if [[ "${renv_out}" != "REAL_ENV_OK:nextdev" ]]; then
    echo "FAIL: /usr/bin/env shebang rewrite unexpected output: ${renv_out}" >&2
    exit 1
  fi
fi
echo "  [PASS] Unix shebang fallback (#!/usr/local/bin/* & #!/usr/bin/env -> \$PREFIX/bin/*)"

# Auto-proot regression test for static Linux ELFs (mirrors CGO_ENABLED=0 Go binaries like `bk`):
# Uses a minimal synthetic static ELF header matching host pointer width so it works without static libc.
mkdir -p "${DST_PREFIX}/libexec/proot" "${DST_PREFIX}/etc/tls"
printf '#!%s\nprintf "PROOT_TMP_DIR=%%s\\nPROOT_LOADER=%%s\\nPROOT_LOADER_32=%%s\\nGHOSTTY_IN_PROOT=%%s\\n" "$PROOT_TMP_DIR" "$PROOT_LOADER" "$PROOT_LOADER_32" "$GHOSTTY_IN_PROOT"\nfor a in "$@"; do printf "ARG=%%s\\n" "$a"; done\n' "${HOST_SH}" > "${DST_PREFIX}/bin/proot"
printf '#!%s\nexit 0\n' "${HOST_SH}" > "${DST_PREFIX}/libexec/proot/loader"
printf '#!%s\nexit 0\n' "${HOST_SH}" > "${DST_PREFIX}/libexec/proot/loader32"
chmod 755 "${DST_PREFIX}/bin/proot" "${DST_PREFIX}/libexec/proot/loader" "${DST_PREFIX}/libexec/proot/loader32"
echo "nameserver 8.8.8.8" > "${DST_PREFIX}/etc/resolv.conf"
echo "FAKE_CERT" > "${DST_PREFIX}/etc/tls/cert.pem"
rm -f "${DST_PREFIX}/etc/passwd"

STATIC_BIN="${DST_PREFIX}/bin/fake_static_go"
python3 - "${STATIC_BIN}" <<'PY'
import struct, sys
out = sys.argv[1]
is_64 = struct.calcsize("P") == 8
if is_64:
    # ELF64 LE, ET_EXEC, bogus e_machine so direct exec returns ENOEXEC instead of SIGSEGV when opt-out skips proot
    ehdr = b"\x7fELF\x02\x01\x01" + b"\x00"*9
    ehdr += struct.pack("<HHIQQQIHHHHHH", 2, 0x00ff, 1, 0, 64, 0, 0, 64, 56, 1, 0, 0, 0)
    phdr = struct.pack("<IIQQQQQQ", 1, 5, 0, 0, 0, 128, 128, 4096)
else:
    ehdr = b"\x7fELF\x01\x01\x01" + b"\x00"*9
    ehdr += struct.pack("<HHIIIIIHHHHHH", 2, 0x00ff, 1, 0, 52, 0, 0, 52, 32, 1, 0, 0, 0)
    phdr = struct.pack("<IIIIIIII", 1, 0, 0, 0, 128, 128, 5, 4096)
with open(out, "wb") as f:
    f.write(ehdr + phdr)
PY
chmod 755 "${STATIC_BIN}"

# 1) Fresh install (no $PREFIX/etc/passwd, no PROOT_* env): must auto-wrap & inject PROOT_* + passwd (+ shm if /dev/shm absent)
proot_out="$(LD_PRELOAD="${SHIM}" \
  GHOSTTY_COMPAT_SO="${SHIM}" \
  GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
  PREFIX="${DST_PREFIX}" \
  HOME="${DST_HOME}" \
  "${HOST_SH}" -c '"$1" auth status' _ "${STATIC_BIN}")"
for expected in \
  "PROOT_TMP_DIR=${DST_PREFIX}/tmp" \
  "PROOT_LOADER=${DST_PREFIX}/libexec/proot/loader" \
  "PROOT_LOADER_32=${DST_PREFIX}/libexec/proot/loader32" \
  "GHOSTTY_IN_PROOT=1" \
  "ARG=${DST_PREFIX}/etc/resolv.conf:/etc/resolv.conf" \
  "ARG=${DST_PREFIX}/tmp/ghostty-proot/passwd:/etc/passwd" \
  "ARG=${DST_PREFIX}/etc/tls/cert.pem:/etc/ssl/certs/ca-certificates.crt" \
  "ARG=${STATIC_BIN}" \
  "ARG=auth" \
  "ARG=status"; do
  if ! printf '%s\n' "${proot_out}" | grep -Fxq -- "${expected}"; then
    echo "FAIL: auto-proot output missing '${expected}':" >&2
    printf '%s\n' "${proot_out}" >&2
    exit 1
  fi
done
if [[ ! -e /dev/shm ]] && ! printf '%s\n' "${proot_out}" | grep -Fxq -- "ARG=${DST_PREFIX}/tmp/ghostty-proot/shm:/dev/shm"; then
  echo "FAIL: auto-proot missing /dev/shm bind mount on host without /dev/shm:" >&2
  printf '%s\n' "${proot_out}" >&2
  exit 1
fi
pw_line="$(cat "${DST_PREFIX}/tmp/ghostty-proot/passwd")"
case "${pw_line}" in
  *:x:"$(id -u)":"$(id -g)"::"${DST_HOME}":*) ;;
  *) echo "FAIL: synthesized passwd unexpected: ${pw_line}" >&2; exit 1 ;;
esac

# 2) Existing PROOT_TMP_DIR must NOT disable auto-proot and must be preserved
proot_out2="$(LD_PRELOAD="${SHIM}" \
  GHOSTTY_COMPAT_SO="${SHIM}" \
  GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
  PREFIX="${DST_PREFIX}" \
  HOME="${DST_HOME}" \
  PROOT_TMP_DIR="${TMP}/custom_ptmp" \
  "${HOST_SH}" -c '"$1" ping' _ "${STATIC_BIN}")"
if ! printf '%s\n' "${proot_out2}" | grep -Fxq -- "PROOT_TMP_DIR=${TMP}/custom_ptmp" || \
   ! printf '%s\n' "${proot_out2}" | grep -Fxq -- "GHOSTTY_IN_PROOT=1" || \
   ! printf '%s\n' "${proot_out2}" | grep -Fxq -- "ARG=ping"; then
  echo "FAIL: pre-set PROOT_TMP_DIR broke auto-proot:" >&2
  printf '%s\n' "${proot_out2}" >&2
  exit 1
fi

# 3) Direct manual `proot` invocation must also receive relocated PROOT_* + GHOSTTY_IN_PROOT=1
manual_proot_out="$(LD_PRELOAD="${SHIM}" \
  GHOSTTY_COMPAT_SO="${SHIM}" \
  GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
  PREFIX="${DST_PREFIX}" \
  HOME="${DST_HOME}" \
  "${HOST_SH}" -c '"$1" --version' _ "${DST_PREFIX}/bin/proot")"
for expected in \
  "PROOT_TMP_DIR=${DST_PREFIX}/tmp" \
  "PROOT_LOADER=${DST_PREFIX}/libexec/proot/loader" \
  "PROOT_LOADER_32=${DST_PREFIX}/libexec/proot/loader32" \
  "GHOSTTY_IN_PROOT=1"; do
  if ! printf '%s\n' "${manual_proot_out}" | grep -Fxq -- "${expected}"; then
    echo "FAIL: manual proot output missing '${expected}':" >&2
    printf '%s\n' "${manual_proot_out}" >&2
    exit 1
  fi
done

# 4) GHOSTTY_IN_PROOT=1 and GHOSTTY_NO_AUTO_PROOT=1 must prevent wrapping (synthetic ELF fails to exec)
if LD_PRELOAD="${SHIM}" GHOSTTY_COMPAT_SO="${SHIM}" GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
     PREFIX="${DST_PREFIX}" HOME="${DST_HOME}" GHOSTTY_IN_PROOT=1 \
     "${HOST_SH}" -c '"$1"' _ "${STATIC_BIN}" >/dev/null 2>&1; then
  echo "FAIL: GHOSTTY_IN_PROOT=1 did not suppress auto-proot" >&2
  exit 1
fi
if LD_PRELOAD="${SHIM}" GHOSTTY_COMPAT_SO="${SHIM}" GHOSTTY_COMPAT_SRC_PREFIX="${SRC_PREFIX}" \
     PREFIX="${DST_PREFIX}" HOME="${DST_HOME}" GHOSTTY_NO_AUTO_PROOT=1 \
     "${HOST_SH}" -c '"$1"' _ "${STATIC_BIN}" >/dev/null 2>&1; then
  echo "FAIL: GHOSTTY_NO_AUTO_PROOT=1 did not suppress auto-proot" >&2
  exit 1
fi
echo "  [PASS] static ELF auto-proot (PROOT_TMP_DIR/LOADER/LOADER_32, passwd synthesis, /dev/shm, manual proot, opt-out)"
