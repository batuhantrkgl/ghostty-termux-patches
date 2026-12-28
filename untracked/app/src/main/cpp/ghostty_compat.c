/*
 * libghostty-compat.so: Zero-server LD_PRELOAD path-translation shim for
 * side-by-side Termux clones (e.g. com.batuhantrkgl.ghostty).
 *
 * Design invariants:
 * - Zero heap allocations (malloc/calloc/free), zero stdio, zero pthread mutexes.
 * - Pure environ scan in constructor (safe before main() calls clearenv()).
 * - Lock-free C11 _Atomic lazy dlsym(RTLD_NEXT, ...) resolution.
 * - Thread-local re-entrancy guard (t_in_shim) + syscall fallback for core ops.
 * - DT_NEEDED: libc.so, libdl.so only (safe regardless of LD_LIBRARY_PATH).
 * - Strips libghostty-compat.so & Termux LD_LIBRARY_PATH on /system/, /apex/,
 *   /vendor/, su, foreign ELF EI_CLASS, and non-bionic PT_INTERP execs.
 * - Rewrites #! shebangs in execve/posix_spawn (handles unpatched scripts and
 *   clone interpreter paths exceeding Linux's 127-byte BINPRM_BUF_SIZE).
 * - Handles AF_UNIX sockaddr_un.sun_path translation cleanly (abstract sockets
 *   untouched; returns ENAMETOOLONG if translated path >= 108 bytes).
 */

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <dirent.h>
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/statvfs.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/types.h>
#include <sys/un.h>
#include <unistd.h>
#include <utime.h>

#ifdef __ANDROID__
#include <fts.h>
#include <ftw.h>
#include <glob.h>
#else
#include <fts.h>
#include <ftw.h>
#include <glob.h>
#include <spawn.h>
#endif

extern char **environ;

#define EXPORT __attribute__((visibility("default")))
#define NOINLINE __attribute__((noinline))

#define COMPAT_SO_BASENAME "libghostty-compat.so"
#define MAX_SHEBANG_DEPTH 4
#define MAX_SYMLINK_DEPTH 8
#define MAX_ENV_STACK 512
#define MAX_ARGV_STACK 256
#define MAX_RULES 20

/* Opaque forward types for API-24 NDK builds lacking <spawn.h> / statx. */
#ifdef __ANDROID__
typedef void *ghostty_psfa_t;
typedef void *ghostty_psa_t;
struct statx;
#else
typedef posix_spawn_file_actions_t ghostty_psfa_t;
typedef posix_spawnattr_t ghostty_psa_t;
#endif

typedef struct {
    const char *src;
    size_t src_len;
    const char *dst;
    size_t dst_len;
} PathRule;

static atomic_int g_cfg_state = 0; /* 0 = uninit, 1 = initializing, 2 = ready */
static _Thread_local int t_in_shim = 0;

static char g_prefix[PATH_MAX];
static char g_home[PATH_MAX];
static char g_files[PATH_MAX];
static char g_apps_pkg[PATH_MAX];
static char g_cache[PATH_MAX];
static char g_data[PATH_MAX];
static char g_compat_so[PATH_MAX];
static char g_termux_lib[PATH_MAX];
static bool g_active = false;

static PathRule g_rules[MAX_RULES];
static int g_rule_count = 0;

#ifdef GHOSTTY_COMPAT_TEST
static char g_test_src_prefix[PATH_MAX];
static char g_test_src_home[PATH_MAX];
static char g_test_src_files[PATH_MAX];
static char g_test_src_apps_pkg[PATH_MAX];
static char g_test_src_cache[PATH_MAX];
static char g_test_src_data[PATH_MAX];
#endif

/* --- Tiny libc-free string helpers --- */

static size_t c_strlen(const char *s) {
    size_t n = 0;
    while (s[n]) n++;
    return n;
}

static bool c_streq(const char *a, const char *b) {
    while (*a && *b && *a == *b) { a++; b++; }
    return *a == *b;
}

static bool c_starts(const char *s, const char *prefix, size_t plen) {
    for (size_t i = 0; i < plen; i++) {
        if (s[i] != prefix[i]) return false;
    }
    return true;
}

static void c_copy(char *dst, size_t dst_sz, const char *src) {
    if (dst_sz == 0) return;
    size_t i = 0;
    while (i + 1 < dst_sz && src[i]) {
        dst[i] = src[i];
        i++;
    }
    dst[i] = '\0';
}

static void c_copy_n(char *dst, size_t dst_sz, const char *src, size_t n) {
    if (dst_sz == 0) return;
    size_t lim = n < dst_sz - 1 ? n : dst_sz - 1;
    for (size_t i = 0; i < lim; i++) dst[i] = src[i];
    dst[lim] = '\0';
}

static bool c_append(char *dst, size_t dst_sz, const char *suffix) {
    size_t cur = c_strlen(dst);
    size_t slen = c_strlen(suffix);
    if (cur + slen + 1 > dst_sz) return false;
    for (size_t i = 0; i <= slen; i++) dst[cur + i] = suffix[i];
    return true;
}

static const char *c_basename(const char *path) {
    const char *last = path;
    for (const char *p = path; *p; p++) {
        if (*p == '/') last = p + 1;
    }
    return last;
}

static bool c_ends_with(const char *s, size_t slen, const char *suffix, size_t suf_len) {
    if (slen < suf_len) return false;
    for (size_t i = 0; i < suf_len; i++) {
        if (s[slen - suf_len + i] != suffix[i]) return false;
    }
    return true;
}

static const char *scan_env(char *const *envp, const char *key) {
    if (!envp) return NULL;
    size_t klen = c_strlen(key);
    for (size_t i = 0; envp[i] != NULL; i++) {
        if (c_starts(envp[i], key, klen) && envp[i][klen] == '=') {
            return envp[i] + klen + 1;
        }
    }
    return NULL;
}

static void add_rule(const char *src, const char *dst) {
    if (!src || !src[0] || !dst || !dst[0]) return;
    if (g_rule_count >= MAX_RULES) return;
    g_rules[g_rule_count].src = src;
    g_rules[g_rule_count].src_len = c_strlen(src);
    g_rules[g_rule_count].dst = dst;
    g_rules[g_rule_count].dst_len = c_strlen(dst);
    g_rule_count++;
}

static void init_config_from_environ(void) {
    int expected = 0;
    if (!atomic_compare_exchange_strong(&g_cfg_state, &expected, 1)) {
        while (atomic_load_explicit(&g_cfg_state, memory_order_acquire) != 2) {
            /* Spin briefly if another thread is finishing init */
        }
        return;
    }

    const char *prefix = scan_env(environ, "PREFIX");
    const char *home = scan_env(environ, "HOME");
    const char *compat = scan_env(environ, "GHOSTTY_COMPAT_SO");
    if (compat && compat[0]) {
        c_copy(g_compat_so, sizeof(g_compat_so), compat);
    }

    if (prefix && prefix[0]) {
        c_copy(g_prefix, sizeof(g_prefix), prefix);
        size_t plen = c_strlen(g_prefix);
        while (plen > 1 && g_prefix[plen - 1] == '/') g_prefix[--plen] = '\0';

        c_copy(g_termux_lib, sizeof(g_termux_lib), g_prefix);
        c_append(g_termux_lib, sizeof(g_termux_lib), "/lib");

        if (home && home[0]) {
            c_copy(g_home, sizeof(g_home), home);
            size_t hlen = c_strlen(g_home);
            while (hlen > 1 && g_home[hlen - 1] == '/') g_home[--hlen] = '\0';
        }

        const char *usr_suf = "/files/usr";
        size_t usr_suf_len = c_strlen(usr_suf);
        if (plen > usr_suf_len && c_ends_with(g_prefix, plen, usr_suf, usr_suf_len)) {
            size_t base = plen - usr_suf_len;
            c_copy_n(g_data, sizeof(g_data), g_prefix, base);
            c_copy_n(g_files, sizeof(g_files), g_prefix, base);
            c_append(g_files, sizeof(g_files), "/files");
            const char *pkg_base = c_basename(g_data);
            if (pkg_base && pkg_base[0]) {
                c_copy(g_apps_pkg, sizeof(g_apps_pkg), g_files);
                c_append(g_apps_pkg, sizeof(g_apps_pkg), "/apps/");
                c_append(g_apps_pkg, sizeof(g_apps_pkg), pkg_base);
            }
            c_copy_n(g_cache, sizeof(g_cache), g_prefix, base);
            c_append(g_cache, sizeof(g_cache), "/cache");
            if (!g_home[0]) {
                c_copy(g_home, sizeof(g_home), g_files);
                c_append(g_home, sizeof(g_home), "/home");
            }
        }

        g_rule_count = 0;
#ifdef GHOSTTY_COMPAT_TEST
        const char *src_root = scan_env(environ, "GHOSTTY_COMPAT_SRC_PREFIX");
        if (src_root && src_root[0]) {
            c_copy(g_test_src_prefix, sizeof(g_test_src_prefix), src_root);
            size_t slen = c_strlen(g_test_src_prefix);
            while (slen > 1 && g_test_src_prefix[slen - 1] == '/') g_test_src_prefix[--slen] = '\0';
            const char *suf = "/files/usr";
            size_t suf_len = c_strlen(suf);
            if (slen > suf_len && c_ends_with(g_test_src_prefix, slen, suf, suf_len)) {
                size_t sbase = slen - suf_len;
                c_copy_n(g_test_src_data, sizeof(g_test_src_data), g_test_src_prefix, sbase);
                c_copy_n(g_test_src_files, sizeof(g_test_src_files), g_test_src_prefix, sbase);
                c_append(g_test_src_files, sizeof(g_test_src_files), "/files");
                c_copy_n(g_test_src_home, sizeof(g_test_src_home), g_test_src_files, c_strlen(g_test_src_files));
                c_append(g_test_src_home, sizeof(g_test_src_home), "/home");
                c_copy_n(g_test_src_apps_pkg, sizeof(g_test_src_apps_pkg), g_test_src_files, c_strlen(g_test_src_files));
                c_append(g_test_src_apps_pkg, sizeof(g_test_src_apps_pkg), "/apps/com.termux");
                c_copy_n(g_test_src_cache, sizeof(g_test_src_cache), g_test_src_data, c_strlen(g_test_src_data));
                c_append(g_test_src_cache, sizeof(g_test_src_cache), "/cache");
            }
            if (!c_streq(g_prefix, g_test_src_prefix)) {
                add_rule(g_test_src_apps_pkg, g_apps_pkg);
                add_rule(g_test_src_prefix, g_prefix);
                add_rule(g_test_src_home, g_home);
                add_rule(g_test_src_files, g_files);
                add_rule(g_test_src_cache, g_cache);
                add_rule(g_test_src_data, g_data);
                g_active = true;
            }
        } else
#endif
        if (!c_streq(g_prefix, "/data/data/com.termux/files/usr") &&
            !c_streq(g_prefix, "/data/user/0/com.termux/files/usr")) {
            add_rule("/data/data/com.termux/files/apps/com.termux", g_apps_pkg);
            add_rule("/data/data/com.termux/files/usr", g_prefix);
            add_rule("/data/data/com.termux/files/home", g_home);
            add_rule("/data/data/com.termux/files", g_files);
            add_rule("/data/data/com.termux/cache", g_cache);
            add_rule("/data/data/com.termux", g_data);
            add_rule("/data/user/0/com.termux/files/apps/com.termux", g_apps_pkg);
            add_rule("/data/user/0/com.termux/files/usr", g_prefix);
            add_rule("/data/user/0/com.termux/files/home", g_home);
            add_rule("/data/user/0/com.termux/files", g_files);
            add_rule("/data/user/0/com.termux/cache", g_cache);
            add_rule("/data/user/0/com.termux", g_data);
            g_active = true;
        }
    }

    atomic_store_explicit(&g_cfg_state, 2, memory_order_release);
}

__attribute__((constructor))
static void ghostty_compat_ctor(void) {
    init_config_from_environ();
}

static inline void ensure_init(void) {
    if (__builtin_expect(atomic_load_explicit(&g_cfg_state, memory_order_acquire) != 2, 0)) {
        init_config_from_environ();
    }
}

static inline bool maybe_relative_termux(const char *p) {
    while (p[0] == '.' && p[1] == '/') p += 2;
    if (p[0] == 'c' && c_starts(p, "com.termux", 10) && (p[10] == '\0' || p[10] == '/')) return true;
    if (p[0] == 'd' && c_starts(p, "data/", 5)) return true;
    if (p[0] == 'u' && c_starts(p, "user/", 5)) return true;
    if (p[0] == '0' && p[1] == '/') return true;
    return false;
}

static inline bool maybe_termux_path(const char *p) {
    if (!p || !p[0]) return false;
    if (p[0] != '/') return maybe_relative_termux(p);
#ifdef GHOSTTY_COMPAT_TEST
    if (g_test_src_data[0] && c_starts(p, g_test_src_data, c_strlen(g_test_src_data))) return true;
#endif
    return p[1] == 'd' && p[2] == 'a' && p[3] == 't' && p[4] == 'a' && p[5] == '/';
}

/* Returns true if rewritten into out (with length <= out_sz - 1); false if unchanged or too long. */
NOINLINE static bool translate_path_slow(const char *src, char *out, size_t out_sz, bool *overflow) {
    if (overflow) *overflow = false;
    ensure_init();
    if (!g_active) return false;
    for (int i = 0; i < g_rule_count; i++) {
        const PathRule *r = &g_rules[i];
        if (!r->dst[0]) continue;
        if (c_starts(src, r->src, r->src_len)) {
            char boundary = src[r->src_len];
            if (boundary == '\0' || boundary == '/') {
                size_t rest_len = c_strlen(src + r->src_len);
                if (r->dst_len + rest_len + 1 > out_sz) {
                    if (overflow) *overflow = true;
                    return false;
                }
                for (size_t k = 0; k < r->dst_len; k++) out[k] = r->dst[k];
                for (size_t k = 0; k <= rest_len; k++) out[r->dst_len + k] = src[r->src_len + k];
                return true;
            }
        }
    }
    return false;
}

static inline void format_proc_fd_path(int fd, char *out, size_t out_sz) {
    c_copy(out, out_sz, "/proc/self/fd/");
    char digits[24];
    int di = 0, v = fd;
    if (v == 0) digits[di++] = '0';
    while (v > 0 && di < 22) { digits[di++] = (char)('0' + (v % 10)); v /= 10; }
    size_t pl = c_strlen(out);
    for (int i = di - 1; i >= 0 && pl + 1 < out_sz; i--) out[pl++] = digits[i];
    out[pl] = '\0';
}

/* Forward declaration: real_readlink / real_syscall are declared below with the rest of the real slots. */
static ssize_t readlink_fd_raw(int dirfd, char *base, size_t base_sz);
static long raw_syscall(long n, long a1, long a2, long a3, long a4, long a5, long a6);

NOINLINE static bool translate_rel_path_slow(int dirfd, const char *src, char *out, size_t out_sz, bool *overflow) {
    if (overflow) *overflow = false;
    ensure_init();
    if (!g_active) return false;
    while (src[0] == '.' && src[1] == '/') src += 2;

    char base[PATH_MAX];
    if (dirfd == AT_FDCWD) {
        long r = raw_syscall(SYS_getcwd, (long)base, (long)sizeof(base), 0, 0, 0, 0);
        if (r <= 1) return false;
        base[sizeof(base) - 1] = '\0';
    } else if (dirfd >= 0) {
        ssize_t rl = readlink_fd_raw(dirfd, base, sizeof(base) - 1);
        if (rl <= 0) return false;
        base[rl] = '\0';
    } else {
        return false;
    }

    size_t blen = c_strlen(base);
    while (blen > 1 && base[blen - 1] == '/') base[--blen] = '\0';

    char joined[PATH_MAX];
    c_copy(joined, sizeof(joined), base);
    if (!(blen == 1 && base[0] == '/')) {
        if (!c_append(joined, sizeof(joined), "/")) return false;
    }
    if (!c_append(joined, sizeof(joined), src)) return false;
    return translate_path_slow(joined, out, out_sz, overflow);
}

static inline const char *tr_path_at(int dirfd, const char *src, char *buf, size_t buf_sz) {
    if (__builtin_expect(!maybe_termux_path(src), 1)) return src;
    if (src[0] == '/') return translate_path_slow(src, buf, buf_sz, NULL) ? buf : src;
    return translate_rel_path_slow(dirfd, src, buf, buf_sz, NULL) ? buf : src;
}

static inline const char *tr_path(const char *src, char *buf, size_t buf_sz) {
    return tr_path_at(AT_FDCWD, src, buf, buf_sz);
}

/* --- Lock-free lazy dlsym(RTLD_NEXT, ...) resolution --- */

typedef _Atomic(void *) sym_slot_t;

static inline void *get_real_sym(const char *name, sym_slot_t *slot) {
    void *fn = atomic_load_explicit(slot, memory_order_acquire);
    if (__builtin_expect(fn != NULL, 1)) return fn;
    int saved_errno = errno;
    t_in_shim++;
    fn = dlsym(RTLD_NEXT, name);
    t_in_shim--;
    if (fn != NULL) {
        atomic_store_explicit(slot, fn, memory_order_release);
    }
    errno = saved_errno;
    return fn;
}

#define DECL_REAL(ret, name, args) \
    typedef ret (*fn_##name##_t) args; \
    static sym_slot_t g_real_##name = NULL; \
    static inline fn_##name##_t real_##name(void) { \
        return (fn_##name##_t)get_real_sym(#name, &g_real_##name); \
    }

/* --- Real function slots --- */
DECL_REAL(int, open, (const char *, int, ...))
DECL_REAL(int, open64, (const char *, int, ...))
DECL_REAL(int, openat, (int, const char *, int, ...))
DECL_REAL(int, openat64, (int, const char *, int, ...))
#ifdef __ANDROID__
DECL_REAL(int, __open_2, (const char *, int))
DECL_REAL(int, __openat_2, (int, const char *, int))
DECL_REAL(ssize_t, __readlink_chk, (const char *, char *, size_t, size_t))
DECL_REAL(ssize_t, __readlinkat_chk, (int, const char *, char *, size_t, size_t))
DECL_REAL(ssize_t, __sendto_chk, (int, const void *, size_t, size_t, int, const struct sockaddr *, socklen_t))
#endif
DECL_REAL(int, creat, (const char *, mode_t))
DECL_REAL(int, creat64, (const char *, mode_t))
DECL_REAL(FILE *, fopen, (const char *, const char *))
DECL_REAL(FILE *, fopen64, (const char *, const char *))
DECL_REAL(FILE *, freopen, (const char *, const char *, FILE *))
DECL_REAL(FILE *, freopen64, (const char *, const char *, FILE *))
DECL_REAL(int, truncate, (const char *, off_t))
DECL_REAL(int, truncate64, (const char *, off64_t))
DECL_REAL(int, mkstemp, (char *))
DECL_REAL(int, mkstemp64, (char *))
DECL_REAL(int, mkostemp, (char *, int))
DECL_REAL(int, mkostemp64, (char *, int))
DECL_REAL(int, mkstemps, (char *, int))
DECL_REAL(int, mkstemps64, (char *, int))
DECL_REAL(int, mkostemps, (char *, int, int))
DECL_REAL(int, mkostemps64, (char *, int, int))
DECL_REAL(char *, mkdtemp, (char *))
DECL_REAL(int, inotify_add_watch, (int, const char *, uint32_t))
DECL_REAL(long, pathconf, (const char *, int))
DECL_REAL(DIR *, opendir, (const char *))
DECL_REAL(int, scandir, (const char *, struct dirent ***, int (*)(const struct dirent *), int (*)(const struct dirent **, const struct dirent **)))
DECL_REAL(int, scandir64, (const char *, struct dirent64 ***, int (*)(const struct dirent64 *), int (*)(const struct dirent64 **, const struct dirent64 **)))
DECL_REAL(int, scandirat, (int, const char *, struct dirent ***, int (*)(const struct dirent *), int (*)(const struct dirent **, const struct dirent **)))
DECL_REAL(int, scandirat64, (int, const char *, struct dirent64 ***, int (*)(const struct dirent64 *), int (*)(const struct dirent64 **, const struct dirent64 **)))
DECL_REAL(int, glob, (const char *, int, int (*)(const char *, int), glob_t *))
DECL_REAL(int, stat, (const char *, struct stat *))
DECL_REAL(int, stat64, (const char *, struct stat64 *))
DECL_REAL(int, lstat, (const char *, struct stat *))
DECL_REAL(int, lstat64, (const char *, struct stat64 *))
DECL_REAL(int, fstatat, (int, const char *, struct stat *, int))
DECL_REAL(int, fstatat64, (int, const char *, struct stat64 *, int))
DECL_REAL(int, statx, (int, const char *, int, unsigned int, struct statx *))
DECL_REAL(int, statfs, (const char *, struct statfs *))
DECL_REAL(int, statfs64, (const char *, struct statfs64 *))
DECL_REAL(int, statvfs, (const char *, struct statvfs *))
DECL_REAL(int, statvfs64, (const char *, struct statvfs64 *))
DECL_REAL(ssize_t, readlink, (const char *, char *, size_t))
DECL_REAL(ssize_t, readlinkat, (int, const char *, char *, size_t))
DECL_REAL(int, symlink, (const char *, const char *))
DECL_REAL(int, symlinkat, (const char *, int, const char *))
DECL_REAL(int, link, (const char *, const char *))
DECL_REAL(int, linkat, (int, const char *, int, const char *, int))
DECL_REAL(char *, realpath, (const char *, char *))
DECL_REAL(int, mkdir, (const char *, mode_t))
DECL_REAL(int, mkdirat, (int, const char *, mode_t))
DECL_REAL(int, rmdir, (const char *))
DECL_REAL(int, unlink, (const char *))
DECL_REAL(int, unlinkat, (int, const char *, int))
DECL_REAL(int, remove, (const char *))
DECL_REAL(int, rename, (const char *, const char *))
DECL_REAL(int, renameat, (int, const char *, int, const char *))
DECL_REAL(int, renameat2, (int, const char *, int, const char *, unsigned int))
DECL_REAL(int, mkfifo, (const char *, mode_t))
DECL_REAL(int, mkfifoat, (int, const char *, mode_t))
DECL_REAL(int, mknod, (const char *, mode_t, dev_t))
DECL_REAL(int, mknodat, (int, const char *, mode_t, dev_t))
DECL_REAL(int, chmod, (const char *, mode_t))
DECL_REAL(int, fchmodat, (int, const char *, mode_t, int))
DECL_REAL(int, chown, (const char *, uid_t, gid_t))
DECL_REAL(int, lchown, (const char *, uid_t, gid_t))
DECL_REAL(int, fchownat, (int, const char *, uid_t, gid_t, int))
DECL_REAL(int, utimensat, (int, const char *, const struct timespec[2], int))
DECL_REAL(int, utime, (const char *, const struct utimbuf *))
DECL_REAL(int, utimes, (const char *, const struct timeval[2]))
DECL_REAL(int, futimesat, (int, const char *, const struct timeval[2]))
DECL_REAL(int, lutimes, (const char *, const struct timeval[2]))
DECL_REAL(int, access, (const char *, int))
DECL_REAL(int, faccessat, (int, const char *, int, int))
DECL_REAL(int, chdir, (const char *))
DECL_REAL(int, chroot, (const char *))
DECL_REAL(int, bind, (int, const struct sockaddr *, socklen_t))
DECL_REAL(int, connect, (int, const struct sockaddr *, socklen_t))
DECL_REAL(ssize_t, sendto, (int, const void *, size_t, int, const struct sockaddr *, socklen_t))
DECL_REAL(void *, dlopen, (const char *, int))
DECL_REAL(int, execve, (const char *, char *const[], char *const[]))
DECL_REAL(int, fexecve, (int, char *const[], char *const[]))
DECL_REAL(int, posix_spawn, (pid_t *, const char *, const ghostty_psfa_t *, const ghostty_psa_t *, char *const[], char *const[]))
DECL_REAL(int, posix_spawnp, (pid_t *, const char *, const ghostty_psfa_t *, const ghostty_psa_t *, char *const[], char *const[]))
DECL_REAL(int, posix_spawn_file_actions_addopen, (ghostty_psfa_t *, int, const char *, int, mode_t))
DECL_REAL(int, posix_spawn_file_actions_addchdir_np, (ghostty_psfa_t *, const char *))
DECL_REAL(int, system, (const char *))
DECL_REAL(FILE *, popen, (const char *, const char *))
#if !defined(__aarch64__) && !defined(__x86_64__) && !defined(__arm__)
DECL_REAL(long, syscall, (long, long, long, long, long, long, long))
#endif

static long direct_syscall(long n, long a1, long a2, long a3, long a4, long a5, long a6) {
    long r;
#if defined(__aarch64__)
    register long x8 __asm__("x8") = n;
    register long x0 __asm__("x0") = a1;
    register long x1 __asm__("x1") = a2;
    register long x2 __asm__("x2") = a3;
    register long x3 __asm__("x3") = a4;
    register long x4 __asm__("x4") = a5;
    register long x5 __asm__("x5") = a6;
    __asm__ __volatile__("svc #0"
        : "+r"(x0)
        : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5)
        : "memory");
    r = x0;
#elif defined(__x86_64__)
    register long r10 __asm__("r10") = a4;
    register long r8  __asm__("r8")  = a5;
    register long r9  __asm__("r9")  = a6;
    __asm__ __volatile__("syscall"
        : "=a"(r)
        : "0"(n), "D"(a1), "S"(a2), "d"(a3), "r"(r10), "r"(r8), "r"(r9)
        : "rcx", "r11", "memory");
#elif defined(__arm__)
    register long r0 __asm__("r0") = a1;
    register long r1 __asm__("r1") = a2;
    register long r2 __asm__("r2") = a3;
    register long r3 __asm__("r3") = a4;
    register long r4 __asm__("r4") = a5;
    register long r5 __asm__("r5") = a6;
    __asm__ __volatile__(
        "push {r7}\n\t"
        "mov r7, %[nr]\n\t"
        "svc #0\n\t"
        "pop {r7}"
        : "+r"(r0)
        : [nr]"r"(n), "r"(r1), "r"(r2), "r"(r3), "r"(r4), "r"(r5)
        : "memory");
    r = r0;
#else
    fn_syscall_t fn = real_syscall();
    return fn ? fn(n, a1, a2, a3, a4, a5, a6) : -1;
#endif
    if ((unsigned long)r >= (unsigned long)-4095L) {
        errno = (int)-r;
        return -1;
    }
    return r;
}

static long raw_syscall(long n, long a1, long a2, long a3, long a4, long a5, long a6) {
    return direct_syscall(n, a1, a2, a3, a4, a5, a6);
}

static ssize_t readlink_fd_raw(int dirfd, char *base, size_t base_sz) {
    char proc_path[64];
    format_proc_fd_path(dirfd, proc_path, sizeof(proc_path));
    int saved = errno;
    ssize_t rl = (ssize_t)raw_syscall(SYS_readlinkat, AT_FDCWD, (long)proc_path, (long)base, (long)base_sz, 0, 0);
    errno = saved;
    return rl;
}

static inline int open_needs_mode(int flags) {
#ifdef O_TMPFILE
    return ((flags & O_CREAT) != 0) || ((flags & O_TMPFILE) == O_TMPFILE);
#else
    return (flags & O_CREAT) != 0;
#endif
}

/* --- A. File Open / Create / Temp --- */

EXPORT int open(const char *path, int flags, ...) {
    mode_t mode = 0;
    int nm = open_needs_mode(flags);
    if (nm) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, unsigned int);
        va_end(ap);
    }
    fn_open_t fn = real_open();
    if (__builtin_expect(!fn, 0)) {
        return (int)raw_syscall(SYS_openat, AT_FDCWD, (long)path, flags, mode, 0, 0);
    }
    if (t_in_shim > 0 || !maybe_termux_path(path)) {
        return nm ? fn(path, flags, mode) : fn(path, flags);
    }
    char buf[PATH_MAX];
    const char *tp = tr_path(path, buf, sizeof(buf));
    return nm ? fn(tp, flags, mode) : fn(tp, flags);
}

EXPORT int open64(const char *path, int flags, ...) {
    mode_t mode = 0;
    int nm = open_needs_mode(flags);
    if (nm) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, unsigned int);
        va_end(ap);
    }
    fn_open64_t fn = real_open64();
    if (!fn) {
        return nm ? open(path, flags, mode) : open(path, flags);
    }
    if (t_in_shim > 0 || !maybe_termux_path(path)) {
        return nm ? fn(path, flags, mode) : fn(path, flags);
    }
    char buf[PATH_MAX];
    const char *tp = tr_path(path, buf, sizeof(buf));
    return nm ? fn(tp, flags, mode) : fn(tp, flags);
}

EXPORT int openat(int dirfd, const char *path, int flags, ...) {
    mode_t mode = 0;
    int nm = open_needs_mode(flags);
    if (nm) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, unsigned int);
        va_end(ap);
    }
    fn_openat_t fn = real_openat();
    if (__builtin_expect(!fn, 0)) {
        return (int)raw_syscall(SYS_openat, dirfd, (long)path, flags, mode, 0, 0);
    }
    if (t_in_shim > 0 || !maybe_termux_path(path)) {
        return nm ? fn(dirfd, path, flags, mode) : fn(dirfd, path, flags);
    }
    char buf[PATH_MAX];
    const char *tp = tr_path_at(dirfd, path, buf, sizeof(buf));
    return nm ? fn(dirfd, tp, flags, mode) : fn(dirfd, tp, flags);
}

EXPORT int openat64(int dirfd, const char *path, int flags, ...) {
    mode_t mode = 0;
    int nm = open_needs_mode(flags);
    if (nm) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, unsigned int);
        va_end(ap);
    }
    fn_openat64_t fn = real_openat64();
    if (!fn) {
        return nm ? openat(dirfd, path, flags, mode) : openat(dirfd, path, flags);
    }
    if (t_in_shim > 0 || !maybe_termux_path(path)) {
        return nm ? fn(dirfd, path, flags, mode) : fn(dirfd, path, flags);
    }
    char buf[PATH_MAX];
    const char *tp = tr_path_at(dirfd, path, buf, sizeof(buf));
    return nm ? fn(dirfd, tp, flags, mode) : fn(dirfd, tp, flags);
}

#ifdef __ANDROID__
EXPORT int __open_2(const char *path, int flags) {
    fn___open_2_t fn = real___open_2();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, flags);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), flags);
}

EXPORT int __openat_2(int dirfd, const char *path, int flags) {
    fn___openat_2_t fn = real___openat_2();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), flags);
}
#endif

EXPORT int creat(const char *path, mode_t mode) {
    fn_creat_t fn = real_creat();
    if (!fn) return open(path, O_WRONLY | O_CREAT | O_TRUNC, mode);
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT int creat64(const char *path, mode_t mode) {
    fn_creat64_t fn = real_creat64();
    if (!fn) return creat(path, mode);
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT FILE *fopen(const char *path, const char *mode) {
    fn_fopen_t fn = real_fopen();
    if (!fn) { errno = ENOSYS; return NULL; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT FILE *fopen64(const char *path, const char *mode) {
    fn_fopen64_t fn = real_fopen64();
    if (!fn) return fopen(path, mode);
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT FILE *freopen(const char *path, const char *mode, FILE *stream) {
    fn_freopen_t fn = real_freopen();
    if (!fn) { errno = ENOSYS; return NULL; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode, stream);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode, stream);
}

EXPORT FILE *freopen64(const char *path, const char *mode, FILE *stream) {
    fn_freopen64_t fn = real_freopen64();
    if (!fn) return freopen(path, mode, stream);
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode, stream);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode, stream);
}

EXPORT int truncate(const char *path, off_t length) {
    fn_truncate_t fn = real_truncate();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, length);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), length);
}

EXPORT int truncate64(const char *path, off64_t length) {
    fn_truncate64_t fn = real_truncate64();
    if (!fn) return truncate(path, (off_t)length);
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, length);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), length);
}

/* Overflow-safe helper: copy ONLY the 6 generated random chars back into caller's template. */
static void copy_back_random6(char *orig_tmpl, const char *real_tmpl, int suffixlen) {
    size_t orig_len = c_strlen(orig_tmpl);
    size_t real_len = c_strlen(real_tmpl);
    if (orig_len < (size_t)suffixlen + 6 || real_len < (size_t)suffixlen + 6) return;
    size_t o_off = orig_len - (size_t)suffixlen - 6;
    size_t r_off = real_len - (size_t)suffixlen - 6;
    for (size_t i = 0; i < 6; i++) orig_tmpl[o_off + i] = real_tmpl[r_off + i];
}

EXPORT int mkstemp(char *tmpl) {
    fn_mkstemp_t fn = real_mkstemp();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl);
    int fd = fn(buf);
    if (fd >= 0) copy_back_random6(tmpl, buf, 0);
    return fd;
}

EXPORT int mkstemp64(char *tmpl) {
    fn_mkstemp64_t fn = real_mkstemp64();
    if (!fn) return mkstemp(tmpl);
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl);
    int fd = fn(buf);
    if (fd >= 0) copy_back_random6(tmpl, buf, 0);
    return fd;
}

EXPORT int mkostemp(char *tmpl, int flags) {
    fn_mkostemp_t fn = real_mkostemp();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl, flags);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl, flags);
    int fd = fn(buf, flags);
    if (fd >= 0) copy_back_random6(tmpl, buf, 0);
    return fd;
}

EXPORT int mkostemp64(char *tmpl, int flags) {
    fn_mkostemp64_t fn = real_mkostemp64();
    if (!fn) return mkostemp(tmpl, flags);
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl, flags);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl, flags);
    int fd = fn(buf, flags);
    if (fd >= 0) copy_back_random6(tmpl, buf, 0);
    return fd;
}

EXPORT int mkstemps(char *tmpl, int suffixlen) {
    fn_mkstemps_t fn = real_mkstemps();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl, suffixlen);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl, suffixlen);
    int fd = fn(buf, suffixlen);
    if (fd >= 0) copy_back_random6(tmpl, buf, suffixlen);
    return fd;
}

EXPORT int mkstemps64(char *tmpl, int suffixlen) {
    fn_mkstemps64_t fn = real_mkstemps64();
    if (!fn) return mkstemps(tmpl, suffixlen);
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl, suffixlen);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl, suffixlen);
    int fd = fn(buf, suffixlen);
    if (fd >= 0) copy_back_random6(tmpl, buf, suffixlen);
    return fd;
}

EXPORT int mkostemps(char *tmpl, int suffixlen, int flags) {
    fn_mkostemps_t fn = real_mkostemps();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl, suffixlen, flags);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl, suffixlen, flags);
    int fd = fn(buf, suffixlen, flags);
    if (fd >= 0) copy_back_random6(tmpl, buf, suffixlen);
    return fd;
}

EXPORT int mkostemps64(char *tmpl, int suffixlen, int flags) {
    fn_mkostemps64_t fn = real_mkostemps64();
    if (!fn) return mkostemps(tmpl, suffixlen, flags);
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl, suffixlen, flags);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl, suffixlen, flags);
    int fd = fn(buf, suffixlen, flags);
    if (fd >= 0) copy_back_random6(tmpl, buf, suffixlen);
    return fd;
}

EXPORT char *mkdtemp(char *tmpl) {
    fn_mkdtemp_t fn = real_mkdtemp();
    if (!fn) { errno = ENOSYS; return NULL; }
    if (t_in_shim > 0 || !maybe_termux_path(tmpl)) return fn(tmpl);
    char buf[PATH_MAX];
    if (!translate_path_slow(tmpl, buf, sizeof(buf), NULL)) return fn(tmpl);
    char *res = fn(buf);
    if (!res) return NULL;
    copy_back_random6(tmpl, buf, 0);
    return tmpl;
}

EXPORT int inotify_add_watch(int fd, const char *path, uint32_t mask) {
    fn_inotify_add_watch_t fn = real_inotify_add_watch();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(fd, path, mask);
    char buf[PATH_MAX];
    return fn(fd, tr_path(path, buf, sizeof(buf)), mask);
}

EXPORT long pathconf(const char *path, int name) {
    fn_pathconf_t fn = real_pathconf();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, name);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), name);
}

/* --- B. Directory & Traversal --- */

EXPORT DIR *opendir(const char *path) {
    fn_opendir_t fn = real_opendir();
    if (!fn) { errno = ENOSYS; return NULL; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)));
}

EXPORT int scandir(const char *dirp, struct dirent ***namelist,
                   int (*filter)(const struct dirent *),
                   int (*compar)(const struct dirent **, const struct dirent **)) {
    fn_scandir_t fn = real_scandir();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(dirp)) return fn(dirp, namelist, filter, compar);
    char buf[PATH_MAX];
    return fn(tr_path(dirp, buf, sizeof(buf)), namelist, filter, compar);
}

EXPORT int scandir64(const char *dirp, struct dirent64 ***namelist,
                     int (*filter)(const struct dirent64 *),
                     int (*compar)(const struct dirent64 **, const struct dirent64 **)) {
    fn_scandir64_t fn = real_scandir64();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(dirp)) return fn(dirp, namelist, filter, compar);
    char buf[PATH_MAX];
    return fn(tr_path(dirp, buf, sizeof(buf)), namelist, filter, compar);
}

EXPORT int scandirat(int dirfd, const char *dirp, struct dirent ***namelist,
                     int (*filter)(const struct dirent *),
                     int (*compar)(const struct dirent **, const struct dirent **)) {
    fn_scandirat_t fn = real_scandirat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(dirp)) return fn(dirfd, dirp, namelist, filter, compar);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, dirp, buf, sizeof(buf)), namelist, filter, compar);
}

EXPORT int scandirat64(int dirfd, const char *dirp, struct dirent64 ***namelist,
                       int (*filter)(const struct dirent64 *),
                       int (*compar)(const struct dirent64 **, const struct dirent64 **)) {
    fn_scandirat64_t fn = real_scandirat64();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(dirp)) return fn(dirfd, dirp, namelist, filter, compar);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, dirp, buf, sizeof(buf)), namelist, filter, compar);
}

EXPORT int glob(const char *pattern, int flags, int (*errfunc)(const char *, int), glob_t *pglob) {
    fn_glob_t fn = real_glob();
    if (!fn) { return GLOB_ABORTED; }
    if (t_in_shim > 0 || !maybe_termux_path(pattern)) return fn(pattern, flags, errfunc, pglob);
    char buf[PATH_MAX];
    return fn(tr_path(pattern, buf, sizeof(buf)), flags, errfunc, pglob);
}

/* --- C. Stat / Filesystem Info --- */

EXPORT int stat(const char *path, struct stat *st) {
    fn_stat_t fn = real_stat();
#ifdef SYS_newfstatat
    if (!fn) return (int)raw_syscall(SYS_newfstatat, AT_FDCWD, (long)path, (long)st, 0, 0, 0);
#else
    if (!fn) { errno = ENOSYS; return -1; }
#endif
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, st);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), st);
}

EXPORT int stat64(const char *path, struct stat64 *st) {
    fn_stat64_t fn = real_stat64();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, st);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), st);
}

EXPORT int lstat(const char *path, struct stat *st) {
    fn_lstat_t fn = real_lstat();
#ifdef SYS_newfstatat
    if (!fn) return (int)raw_syscall(SYS_newfstatat, AT_FDCWD, (long)path, (long)st, AT_SYMLINK_NOFOLLOW, 0, 0);
#else
    if (!fn) { errno = ENOSYS; return -1; }
#endif
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, st);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), st);
}

EXPORT int lstat64(const char *path, struct stat64 *st) {
    fn_lstat64_t fn = real_lstat64();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, st);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), st);
}

EXPORT int fstatat(int dirfd, const char *path, struct stat *st, int flags) {
    fn_fstatat_t fn = real_fstatat();
#ifdef SYS_newfstatat
    if (!fn) return (int)raw_syscall(SYS_newfstatat, dirfd, (long)path, (long)st, flags, 0, 0);
#else
    if (!fn) { errno = ENOSYS; return -1; }
#endif
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, st, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), st, flags);
}

EXPORT int fstatat64(int dirfd, const char *path, struct stat64 *st, int flags) {
    fn_fstatat64_t fn = real_fstatat64();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, st, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), st, flags);
}

EXPORT int statx(int dirfd, const char *path, int flags, unsigned int mask, struct statx *buf_out) {
    fn_statx_t fn = real_statx();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, flags, mask, buf_out);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), flags, mask, buf_out);
}

EXPORT int statfs(const char *path, struct statfs *buf_out) {
    fn_statfs_t fn = real_statfs();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, buf_out);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), buf_out);
}

EXPORT int statfs64(const char *path, struct statfs64 *buf_out) {
    fn_statfs64_t fn = real_statfs64();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, buf_out);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), buf_out);
}

EXPORT int statvfs(const char *path, struct statvfs *buf_out) {
    fn_statvfs_t fn = real_statvfs();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, buf_out);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), buf_out);
}

EXPORT int statvfs64(const char *path, struct statvfs64 *buf_out) {
    fn_statvfs64_t fn = real_statvfs64();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, buf_out);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), buf_out);
}

/* --- D. Links / Symlinks / Readlink / Realpath --- */

static ssize_t rewrite_readlink_out(ssize_t r, char *out, size_t bufsiz) {
    if (r <= 0 || !out || bufsiz == 0) return r;
    size_t n = (size_t)r;
    if (n >= PATH_MAX) return r;
    char tmp[PATH_MAX];
    c_copy_n(tmp, sizeof(tmp), out, n);
    if (tmp[0] != '/' || !maybe_termux_path(tmp)) return r;
    char rewritten[PATH_MAX];
    if (!translate_path_slow(tmp, rewritten, sizeof(rewritten), NULL)) return r;
    size_t rlen = c_strlen(rewritten);
    size_t copy_len = rlen < bufsiz ? rlen : bufsiz;
    for (size_t i = 0; i < copy_len; i++) out[i] = rewritten[i];
    return (ssize_t)copy_len;
}

EXPORT ssize_t readlink(const char *path, char *out, size_t bufsiz) {
    fn_readlink_t fn = real_readlink();
    if (!fn) return (ssize_t)raw_syscall(SYS_readlinkat, AT_FDCWD, (long)path, (long)out, (long)bufsiz, 0, 0);
    if (t_in_shim > 0) return fn(path, out, bufsiz);
    char buf[PATH_MAX];
    ssize_t r = fn(tr_path(path, buf, sizeof(buf)), out, bufsiz);
    return rewrite_readlink_out(r, out, bufsiz);
}

EXPORT ssize_t readlinkat(int dirfd, const char *path, char *out, size_t bufsiz) {
    fn_readlinkat_t fn = real_readlinkat();
    if (!fn) return (ssize_t)raw_syscall(SYS_readlinkat, dirfd, (long)path, (long)out, (long)bufsiz, 0, 0);
    if (t_in_shim > 0) return fn(dirfd, path, out, bufsiz);
    char buf[PATH_MAX];
    ssize_t r = fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), out, bufsiz);
    return rewrite_readlink_out(r, out, bufsiz);
}

#ifdef __ANDROID__
EXPORT ssize_t __readlink_chk(const char *path, char *out, size_t len, size_t buflen) {
    fn___readlink_chk_t fn = real___readlink_chk();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(path, out, len, buflen);
    char buf[PATH_MAX];
    ssize_t r = fn(tr_path(path, buf, sizeof(buf)), out, len, buflen);
    size_t max_safe = len < buflen ? len : buflen;
    return rewrite_readlink_out(r, out, max_safe);
}

EXPORT ssize_t __readlinkat_chk(int dirfd, const char *path, char *out, size_t len, size_t buflen) {
    fn___readlinkat_chk_t fn = real___readlinkat_chk();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(dirfd, path, out, len, buflen);
    char buf[PATH_MAX];
    ssize_t r = fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), out, len, buflen);
    size_t max_safe = len < buflen ? len : buflen;
    return rewrite_readlink_out(r, out, max_safe);
}
#endif

EXPORT int symlink(const char *target, const char *linkpath) {
    fn_symlink_t fn = real_symlink();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(target, linkpath);
    char b1[PATH_MAX], b2[PATH_MAX];
    return fn(tr_path(target, b1, sizeof(b1)), tr_path(linkpath, b2, sizeof(b2)));
}

EXPORT int symlinkat(const char *target, int newdirfd, const char *linkpath) {
    fn_symlinkat_t fn = real_symlinkat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(target, newdirfd, linkpath);
    char b1[PATH_MAX], b2[PATH_MAX];
    return fn(tr_path(target, b1, sizeof(b1)), newdirfd, tr_path_at(newdirfd, linkpath, b2, sizeof(b2)));
}

EXPORT int link(const char *oldpath, const char *newpath) {
    fn_link_t fn = real_link();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(oldpath, newpath);
    char b1[PATH_MAX], b2[PATH_MAX];
    return fn(tr_path(oldpath, b1, sizeof(b1)), tr_path(newpath, b2, sizeof(b2)));
}

EXPORT int linkat(int olddirfd, const char *oldpath, int newdirfd, const char *newpath, int flags) {
    fn_linkat_t fn = real_linkat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(olddirfd, oldpath, newdirfd, newpath, flags);
    char b1[PATH_MAX], b2[PATH_MAX];
    return fn(olddirfd, tr_path_at(olddirfd, oldpath, b1, sizeof(b1)),
              newdirfd, tr_path_at(newdirfd, newpath, b2, sizeof(b2)), flags);
}

EXPORT char *realpath(const char *path, char *resolved) {
    fn_realpath_t fn = real_realpath();
    if (!fn) { errno = ENOSYS; return NULL; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, resolved);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), resolved);
}

/* --- E. Create / Remove / Rename --- */

EXPORT int mkdir(const char *path, mode_t mode) {
    fn_mkdir_t fn = real_mkdir();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT int mkdirat(int dirfd, const char *path, mode_t mode) {
    fn_mkdirat_t fn = real_mkdirat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, mode);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), mode);
}

EXPORT int rmdir(const char *path) {
    fn_rmdir_t fn = real_rmdir();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)));
}

EXPORT int unlink(const char *path) {
    fn_unlink_t fn = real_unlink();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)));
}

EXPORT int unlinkat(int dirfd, const char *path, int flags) {
    fn_unlinkat_t fn = real_unlinkat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), flags);
}

EXPORT int remove(const char *path) {
    fn_remove_t fn = real_remove();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)));
}

EXPORT int rename(const char *oldpath, const char *newpath) {
    fn_rename_t fn = real_rename();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(oldpath, newpath);
    char b1[PATH_MAX], b2[PATH_MAX];
    return fn(tr_path(oldpath, b1, sizeof(b1)), tr_path(newpath, b2, sizeof(b2)));
}

EXPORT int renameat(int olddirfd, const char *oldpath, int newdirfd, const char *newpath) {
    fn_renameat_t fn = real_renameat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(olddirfd, oldpath, newdirfd, newpath);
    char b1[PATH_MAX], b2[PATH_MAX];
    return fn(olddirfd, tr_path_at(olddirfd, oldpath, b1, sizeof(b1)),
              newdirfd, tr_path_at(newdirfd, newpath, b2, sizeof(b2)));
}

EXPORT int renameat2(int olddirfd, const char *oldpath, int newdirfd, const char *newpath, unsigned int flags) {
    fn_renameat2_t fn = real_renameat2();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(olddirfd, oldpath, newdirfd, newpath, flags);
    char b1[PATH_MAX], b2[PATH_MAX];
    return fn(olddirfd, tr_path_at(olddirfd, oldpath, b1, sizeof(b1)),
              newdirfd, tr_path_at(newdirfd, newpath, b2, sizeof(b2)), flags);
}

EXPORT int mkfifo(const char *path, mode_t mode) {
    fn_mkfifo_t fn = real_mkfifo();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT int mkfifoat(int dirfd, const char *path, mode_t mode) {
    fn_mkfifoat_t fn = real_mkfifoat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, mode);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), mode);
}

EXPORT int mknod(const char *path, mode_t mode, dev_t dev) {
    fn_mknod_t fn = real_mknod();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode, dev);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode, dev);
}

EXPORT int mknodat(int dirfd, const char *path, mode_t mode, dev_t dev) {
    fn_mknodat_t fn = real_mknodat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, mode, dev);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), mode, dev);
}

/* --- F. Metadata --- */

EXPORT int chmod(const char *path, mode_t mode) {
    fn_chmod_t fn = real_chmod();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT int fchmodat(int dirfd, const char *path, mode_t mode, int flags) {
    fn_fchmodat_t fn = real_fchmodat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, mode, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), mode, flags);
}

EXPORT int chown(const char *path, uid_t owner, gid_t group) {
    fn_chown_t fn = real_chown();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, owner, group);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), owner, group);
}

EXPORT int lchown(const char *path, uid_t owner, gid_t group) {
    fn_lchown_t fn = real_lchown();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, owner, group);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), owner, group);
}

EXPORT int fchownat(int dirfd, const char *path, uid_t owner, gid_t group, int flags) {
    fn_fchownat_t fn = real_fchownat();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, owner, group, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), owner, group, flags);
}

EXPORT int utimensat(int dirfd, const char *path, const struct timespec times[2], int flags) {
    fn_utimensat_t fn = real_utimensat();
    if (!fn) { errno = ENOSYS; return -1; }
    const char * volatile vp = path;
    if (!vp || t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, times, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), times, flags);
}

EXPORT int utime(const char *path, const struct utimbuf *times) {
    fn_utime_t fn = real_utime();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, times);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), times);
}

EXPORT int utimes(const char *path, const struct timeval times[2]) {
    fn_utimes_t fn = real_utimes();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, times);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), times);
}

EXPORT int futimesat(int dirfd, const char *path, const struct timeval times[2]) {
    fn_futimesat_t fn = real_futimesat();
    if (!fn) { errno = ENOSYS; return -1; }
    const char * volatile vp = path;
    if (!vp || t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, times);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), times);
}

EXPORT int lutimes(const char *path, const struct timeval times[2]) {
    fn_lutimes_t fn = real_lutimes();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, times);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), times);
}

/* --- G. Access / CWD / Root --- */

EXPORT int access(const char *path, int mode) {
    fn_access_t fn = real_access();
    if (!fn) return (int)raw_syscall(SYS_faccessat, AT_FDCWD, (long)path, mode, 0, 0, 0);
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path, mode);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)), mode);
}

EXPORT int faccessat(int dirfd, const char *path, int mode, int flags) {
    fn_faccessat_t fn = real_faccessat();
    if (!fn) return (int)raw_syscall(SYS_faccessat, dirfd, (long)path, mode, flags, 0, 0);
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(dirfd, path, mode, flags);
    char buf[PATH_MAX];
    return fn(dirfd, tr_path_at(dirfd, path, buf, sizeof(buf)), mode, flags);
}

EXPORT int chdir(const char *path) {
    fn_chdir_t fn = real_chdir();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)));
}

EXPORT int chroot(const char *path) {
    fn_chroot_t fn = real_chroot();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(path);
    char buf[PATH_MAX];
    return fn(tr_path(path, buf, sizeof(buf)));
}

/* --- I. Unix Domain Sockets --- */

static int translate_sockaddr_un(const struct sockaddr *addr, socklen_t addrlen,
                                 struct sockaddr_un *out, socklen_t *out_len) {
    if (!addr || addr->sa_family != AF_UNIX || addrlen <= (socklen_t)offsetof(struct sockaddr_un, sun_path)) {
        return 0; /* Not AF_UNIX path socket */
    }
    const struct sockaddr_un *un = (const struct sockaddr_un *)addr;
    if (un->sun_path[0] == '\0') return 0; /* Abstract namespace socket */

    size_t max_in = (size_t)addrlen - offsetof(struct sockaddr_un, sun_path);
    if (max_in >= sizeof(un->sun_path)) max_in = sizeof(un->sun_path) - 1;
    char in_path[sizeof(un->sun_path)];
    size_t in_len = 0;
    while (in_len < max_in && un->sun_path[in_len] != '\0') {
        in_path[in_len] = un->sun_path[in_len];
        in_len++;
    }
    in_path[in_len] = '\0';

    if (!maybe_termux_path(in_path)) return 0;
    char translated[PATH_MAX];
    bool overflow = false;
    if (!translate_path_slow(in_path, translated, sizeof(translated), &overflow)) {
        return overflow ? -1 : 0;
    }
    size_t tlen = c_strlen(translated);
    if (tlen >= sizeof(out->sun_path)) {
        errno = ENAMETOOLONG;
        return -1;
    }
    memset(out, 0, sizeof(*out));
    out->sun_family = AF_UNIX;
    for (size_t i = 0; i <= tlen; i++) out->sun_path[i] = translated[i];
    *out_len = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + tlen + 1);
    return 1;
}

EXPORT int bind(int sockfd, const struct sockaddr *addr, socklen_t addrlen) {
    fn_bind_t fn = real_bind();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(sockfd, addr, addrlen);
    struct sockaddr_un un;
    socklen_t new_len = 0;
    int tr = translate_sockaddr_un(addr, addrlen, &un, &new_len);
    if (tr < 0) return -1;
    return tr > 0 ? fn(sockfd, (const struct sockaddr *)&un, new_len) : fn(sockfd, addr, addrlen);
}

EXPORT int connect(int sockfd, const struct sockaddr *addr, socklen_t addrlen) {
    fn_connect_t fn = real_connect();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(sockfd, addr, addrlen);
    struct sockaddr_un un;
    socklen_t new_len = 0;
    int tr = translate_sockaddr_un(addr, addrlen, &un, &new_len);
    if (tr < 0) return -1;
    return tr > 0 ? fn(sockfd, (const struct sockaddr *)&un, new_len) : fn(sockfd, addr, addrlen);
}

EXPORT ssize_t sendto(int sockfd, const void *buf, size_t len, int flags,
                      const struct sockaddr *addr, socklen_t addrlen) {
    fn_sendto_t fn = real_sendto();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !addr) return fn(sockfd, buf, len, flags, addr, addrlen);
    struct sockaddr_un un;
    socklen_t new_len = 0;
    int tr = translate_sockaddr_un(addr, addrlen, &un, &new_len);
    if (tr < 0) return -1;
    return tr > 0 ? fn(sockfd, buf, len, flags, (const struct sockaddr *)&un, new_len)
                  : fn(sockfd, buf, len, flags, addr, addrlen);
}

#ifdef __ANDROID__
EXPORT ssize_t __sendto_chk(int sockfd, const void *buf, size_t len, size_t buflen,
                            int flags, const struct sockaddr *addr, socklen_t addrlen) {
    fn___sendto_chk_t fn = real___sendto_chk();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0 || !addr) return fn(sockfd, buf, len, buflen, flags, addr, addrlen);
    struct sockaddr_un un;
    socklen_t new_len = 0;
    int tr = translate_sockaddr_un(addr, addrlen, &un, &new_len);
    if (tr < 0) return -1;
    return tr > 0 ? fn(sockfd, buf, len, buflen, flags, (const struct sockaddr *)&un, new_len)
                  : fn(sockfd, buf, len, buflen, flags, addr, addrlen);
}
#endif

/* --- J. Dynamic Loader --- */

EXPORT void *dlopen(const char *filename, int flags) {
    fn_dlopen_t fn = real_dlopen();
    if (!fn) return NULL;
    if (t_in_shim > 0 || !maybe_termux_path(filename)) return fn(filename, flags);
    char buf[PATH_MAX];
    return fn(tr_path(filename, buf, sizeof(buf)), flags);
}

/* --- H. Exec / Spawn Helpers --- */

static bool is_system_path(const char *path) {
    static const char *const kSysPrefixes[] = {
        "/system/", "/apex/", "/vendor/", "/product/",
        "/system_ext/", "/odm/", "/sbin/", "/debug_ramdisk/", NULL
    };
    if (!path) return false;
    for (int i = 0; kSysPrefixes[i] != NULL; i++) {
        size_t len = c_strlen(kSysPrefixes[i]);
        if (c_starts(path, kSysPrefixes[i], len)) return true;
    }
    return false;
}

static bool is_su_binary(const char *path) {
    return path && c_streq(c_basename(path), "su");
}

static bool is_our_so_token(const char *tok, size_t tlen) {
    const char *base = tok;
    for (size_t i = 0; i < tlen; i++) {
        if (tok[i] == '/') base = tok + i + 1;
    }
    size_t blen = (size_t)(tok + tlen - base);
    const char *our_base = COMPAT_SO_BASENAME;
    size_t our_len = c_strlen(our_base);
    if (blen == our_len && c_starts(base, our_base, our_len)) return true;
    if (g_compat_so[0] && tlen == c_strlen(g_compat_so) && c_starts(tok, g_compat_so, tlen)) return true;
    return false;
}

/* Inspect first bytes of target ELF for EI_CLASS mismatch or foreign PT_INTERP. */
static bool is_foreign_elf(const char *path) {
    /* Use direct_syscall: execve_core may run inside a vfork() child sharing parent TLS/t_in_shim. */
    int saved = errno;
    int fd = (int)direct_syscall(SYS_openat, AT_FDCWD, (long)path, O_RDONLY | O_CLOEXEC, 0, 0, 0);
    if (fd < 0) { errno = saved; return false; }

    unsigned char hdr[512];
    ssize_t n = (ssize_t)direct_syscall(SYS_read, fd, (long)hdr, (long)sizeof(hdr), 0, 0, 0);
    direct_syscall(SYS_close, fd, 0, 0, 0, 0, 0);
    errno = saved;
    if (n < 64 || hdr[0] != 0x7f || hdr[1] != 'E' || hdr[2] != 'L' || hdr[3] != 'F') {
        return false;
    }

#if defined(__LP64__)
    if (hdr[EI_CLASS] != ELFCLASS64) return true;
#else
    if (hdr[EI_CLASS] != ELFCLASS32) return true;
#endif

#ifdef __ANDROID__
    if (hdr[EI_CLASS] == ELFCLASS64 && (size_t)n >= sizeof(Elf64_Ehdr)) {
        const Elf64_Ehdr *eh = (const Elf64_Ehdr *)hdr;
        if (eh->e_phoff <= (size_t)n &&
            (size_t)eh->e_phnum <= ((size_t)n - eh->e_phoff) / sizeof(Elf64_Phdr)) {
            for (int i = 0; i < eh->e_phnum; i++) {
                const Elf64_Phdr *ph = (const Elf64_Phdr *)(hdr + eh->e_phoff + (size_t)i * sizeof(Elf64_Phdr));
                if (ph->p_type == PT_INTERP &&
                    ph->p_offset <= (size_t)n &&
                    ph->p_filesz <= (size_t)n - ph->p_offset &&
                    ph->p_filesz > 0) {
                    const char *interp = (const char *)(hdr + ph->p_offset);
                    if (!c_starts(interp, "/system/bin/linker", 18)) return true;
                }
            }
        }
    }
#endif
    return false;
}

static bool follow_symlinks_bounded(const char *path, char *out, size_t out_sz) {
    c_copy(out, out_sz, path);
    int saved = errno;
    for (int depth = 0; depth < MAX_SYMLINK_DEPTH; depth++) {
        char linkbuf[PATH_MAX];
        ssize_t rl = (ssize_t)direct_syscall(SYS_readlinkat, AT_FDCWD, (long)out, (long)linkbuf, (long)(sizeof(linkbuf) - 1), 0, 0);
        if (rl <= 0) break;
        linkbuf[rl] = '\0';
        char tr[PATH_MAX];
        const char *resolved = tr_path(linkbuf, tr, sizeof(tr));
        if (resolved[0] == '/') {
            c_copy(out, out_sz, resolved);
        } else {
            char dir[PATH_MAX];
            c_copy(dir, sizeof(dir), out);
            size_t dl = c_strlen(dir);
            while (dl > 0 && dir[dl - 1] != '/') dl--;
            dir[dl] = '\0';
            if (!c_append(dir, sizeof(dir), resolved)) break;
            c_copy(out, out_sz, dir);
        }
    }
    errno = saved;
    return true;
}

/* Strip libghostty-compat.so (or all LD_PRELOAD for su) and Termux LD_LIBRARY_PATH. */
static char *const *build_stripped_env(char *const *envp, bool clear_all_preload,
                                       char *preload_buf, size_t preload_sz,
                                       char **stack_env, size_t stack_cap,
                                       char ***heap_mmap_out, size_t *mmap_sz_out) {
    *heap_mmap_out = NULL;
    *mmap_sz_out = 0;
    if (!envp) return NULL;

    size_t count = 0;
    while (envp[count] != NULL) count++;

    char **dst = stack_env;
    if (count + 1 > stack_cap) {
        size_t bytes = (count + 1) * sizeof(char *);
        void *m = mmap(NULL, bytes, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (m == MAP_FAILED) return envp;
        dst = (char **)m;
        *heap_mmap_out = dst;
        *mmap_sz_out = bytes;
    }

    size_t out_i = 0;
    for (size_t i = 0; i < count; i++) {
        const char *e = envp[i];
        if (c_starts(e, "LD_PRELOAD=", 11)) {
            if (clear_all_preload) continue;
            const char *val = e + 11;
            preload_buf[0] = '\0';
            c_copy(preload_buf, preload_sz, "LD_PRELOAD=");
            bool kept_any = false;
            const char *p = val;
            while (*p) {
                while (*p == ':' || *p == ' ') p++;
                if (!*p) break;
                const char *start = p;
                while (*p && *p != ':' && *p != ' ') p++;
                size_t tlen = (size_t)(p - start);
                if (!is_our_so_token(start, tlen)) {
                    size_t cur = c_strlen(preload_buf);
                    if (kept_any && cur + 1 < preload_sz) {
                        preload_buf[cur++] = ':';
                        preload_buf[cur] = '\0';
                    }
                    if (cur + tlen + 1 < preload_sz) {
                        for (size_t k = 0; k < tlen; k++) preload_buf[cur + k] = start[k];
                        preload_buf[cur + tlen] = '\0';
                        kept_any = true;
                    }
                }
            }
            if (kept_any) dst[out_i++] = preload_buf;
            continue;
        }
        if (c_starts(e, "LD_LIBRARY_PATH=", 16)) {
            const char *val = e + 16;
            if (g_termux_lib[0] && c_streq(val, g_termux_lib)) continue;
            if (c_starts(val, "/data/data/com.termux/", 22)) continue;
        }
        dst[out_i++] = envp[i];
    }
    dst[out_i] = NULL;
    return dst;
}

typedef struct {
    bool is_shebang;
    char interp[PATH_MAX];
    char optarg[256];
    bool has_optarg;
    bool changed;
} ShebangInfo;

/* Map standard Unix shebangs (e.g. #!/usr/bin/env, #!/bin/sh, #!/usr/bin/node)
 * to $PREFIX/bin/<name> when the host interpreter does not exist on Android. */
static bool resolve_unix_shebang(const char *orig, char *out, size_t out_sz) {
    if (!g_active || !orig || !g_prefix[0]) return false;
    static const char *const kUnixBins[] = { "/usr/bin/", "/bin/", "/usr/local/bin/", NULL };
    const char *name = NULL;
    for (int i = 0; kUnixBins[i] != NULL; i++) {
        size_t plen = c_strlen(kUnixBins[i]);
        if (c_starts(orig, kUnixBins[i], plen) && orig[plen] != '\0' &&
            strchr(orig + plen, '/') == NULL) {
            name = orig + plen;
            break;
        }
    }
    if (!name) return false;
    /* Leave real host interpreters alone when present (e.g. Linux CI). */
    if (direct_syscall(SYS_faccessat, AT_FDCWD, (long)orig, X_OK, 0, 0, 0) == 0) return false;
    char cand[PATH_MAX];
    c_copy(cand, sizeof(cand), g_prefix);
    if (!c_append(cand, sizeof(cand), "/bin/") || !c_append(cand, sizeof(cand), name)) return false;
    if (direct_syscall(SYS_faccessat, AT_FDCWD, (long)cand, X_OK, 0, 0, 0) != 0) return false;
    c_copy(out, out_sz, cand);
    return true;
}

/* Returns 0 if not shebang / unchanged, 1 if rewritten, -1 on permission error (errno set). */
static int probe_shebang(const char *path, ShebangInfo *info) {
    memset(info, 0, sizeof(*info));
    /* Use direct_syscall: execve_core may run inside a vfork() child sharing parent TLS/t_in_shim. */
    int saved = errno;
#ifdef SYS_newfstatat
    {
        struct stat st;
        int sr = (int)direct_syscall(SYS_newfstatat, AT_FDCWD, (long)path, (long)&st, 0, 0, 0);
        if (sr != 0) { errno = saved; return 0; }
        if (S_ISDIR(st.st_mode)) { errno = EACCES; return -1; }
    }
#endif
    {
        int ar = (int)direct_syscall(SYS_faccessat, AT_FDCWD, (long)path, X_OK, 0, 0, 0);
        if (ar != 0) { return -1; } /* Preserve EACCES / ENOENT */
    }

    int fd = (int)direct_syscall(SYS_openat, AT_FDCWD, (long)path, O_RDONLY | O_CLOEXEC, 0, 0, 0);
    if (fd < 0) { errno = saved; return 0; }

    char buf[256];
    ssize_t n = (ssize_t)direct_syscall(SYS_read, fd, (long)buf, (long)(sizeof(buf) - 1), 0, 0, 0);
    direct_syscall(SYS_close, fd, 0, 0, 0, 0, 0);
    errno = saved;
    if (n < 3 || buf[0] != '#' || buf[1] != '!') return 0;
    buf[n] = '\0';

    /* Find newline */
    ssize_t eol = 2;
    while (eol < n && buf[eol] != '\n') eol++;
    while (eol > 2 && (buf[eol - 1] == '\r' || buf[eol - 1] == ' ' || buf[eol - 1] == '\t')) eol--;
    buf[eol] = '\0';

    const char *p = buf + 2;
    while (*p == ' ' || *p == '\t') p++;
    if (!*p) return 0;

    const char *interp_start = p;
    while (*p && *p != ' ' && *p != '\t') p++;
    size_t interp_len = (size_t)(p - interp_start);
    char orig_interp[PATH_MAX];
    c_copy_n(orig_interp, sizeof(orig_interp), interp_start, interp_len);

    while (*p == ' ' || *p == '\t') p++;
    if (*p) {
        c_copy(info->optarg, sizeof(info->optarg), p);
        info->has_optarg = true;
    }

    info->is_shebang = true;
    char new_interp[PATH_MAX];
    bool translated = maybe_termux_path(orig_interp) &&
                      translate_path_slow(orig_interp, new_interp, sizeof(new_interp), NULL);
    if (!translated) {
        translated = resolve_unix_shebang(orig_interp, new_interp, sizeof(new_interp));
    }
    if (translated) {
        c_copy(info->interp, sizeof(info->interp), new_interp);
        info->changed = true;
    } else {
        c_copy(info->interp, sizeof(info->interp), orig_interp);
        info->changed = (eol >= 127); /* Force rewrite if interpreter line exceeds 127-byte BINPRM limit */
    }
    return info->changed ? 1 : 0;
}

static bool is_proot_binary(const char *path) {
    const char *base = path ? c_basename(path) : "";
    return c_streq(base, "proot") || c_streq(base, "loader") || c_streq(base, "loader32");
}

static bool is_proot_main_binary(const char *path) {
    const char *base = path ? c_basename(path) : "";
    return c_streq(base, "proot");
}

/* Detect statically linked foreign ELFs (e.g. CGO_ENABLED=0 linux_arm64 Go binaries like `bk`)
 * that have neither PT_INTERP nor PT_DYNAMIC and therefore bypass LD_PRELOAD and fail DNS
 * because /etc/resolv.conf does not exist on Android. */
static bool is_static_elf(const char *path) {
    int saved = errno;
    int fd = (int)direct_syscall(SYS_openat, AT_FDCWD, (long)path, O_RDONLY | O_CLOEXEC, 0, 0, 0);
    if (fd < 0) { errno = saved; return false; }

    unsigned char hdr[1024];
    ssize_t n = (ssize_t)direct_syscall(SYS_read, fd, (long)hdr, (long)sizeof(hdr), 0, 0, 0);
    direct_syscall(SYS_close, fd, 0, 0, 0, 0, 0);
    errno = saved;
    if (n < 64 || hdr[0] != 0x7f || hdr[1] != 'E' || hdr[2] != 'L' || hdr[3] != 'F') {
        return false;
    }

    bool has_interp = false, has_dynamic = false;
#if defined(__LP64__)
    if (hdr[EI_CLASS] != ELFCLASS64 || (size_t)n < sizeof(Elf64_Ehdr)) return false;
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)hdr;
    if (eh->e_type != ET_EXEC && eh->e_type != ET_DYN) return false;
    if (eh->e_phnum == 0 || eh->e_phoff > (size_t)n ||
        (size_t)eh->e_phnum > ((size_t)n - eh->e_phoff) / sizeof(Elf64_Phdr)) {
        return false;
    }
    for (int i = 0; i < eh->e_phnum; i++) {
        const Elf64_Phdr *ph = (const Elf64_Phdr *)(hdr + eh->e_phoff + (size_t)i * sizeof(Elf64_Phdr));
        if (ph->p_type == PT_INTERP) has_interp = true;
        else if (ph->p_type == PT_DYNAMIC) has_dynamic = true;
    }
#else
    if (hdr[EI_CLASS] != ELFCLASS32 || (size_t)n < sizeof(Elf32_Ehdr)) return false;
    const Elf32_Ehdr *eh = (const Elf32_Ehdr *)hdr;
    if (eh->e_type != ET_EXEC && eh->e_type != ET_DYN) return false;
    if (eh->e_phnum == 0 || eh->e_phoff > (size_t)n ||
        (size_t)eh->e_phnum > ((size_t)n - eh->e_phoff) / sizeof(Elf32_Phdr)) {
        return false;
    }
    for (int i = 0; i < eh->e_phnum; i++) {
        const Elf32_Phdr *ph = (const Elf32_Phdr *)(hdr + eh->e_phoff + (size_t)i * sizeof(Elf32_Phdr));
        if (ph->p_type == PT_INTERP) has_interp = true;
        else if (ph->p_type == PT_DYNAMIC) has_dynamic = true;
    }
#endif
    return !has_interp && !has_dynamic;
}

static bool read_self_comm(char *comm, size_t comm_sz) {
    int fd = (int)direct_syscall(SYS_openat, AT_FDCWD, (long)"/proc/self/comm", O_RDONLY | O_CLOEXEC, 0, 0, 0);
    if (fd < 0) return false;
    ssize_t n = (ssize_t)direct_syscall(SYS_read, fd, (long)comm, (long)(comm_sz - 1), 0, 0, 0);
    direct_syscall(SYS_close, fd, 0, 0, 0, 0, 0);
    if (n <= 0) return false;
    while (n > 0 && (comm[n - 1] == '\n' || comm[n - 1] == '\r')) n--;
    comm[n] = '\0';
    return true;
}

static bool is_sshd_caller(void) {
    char comm[32];
    if (!read_self_comm(comm, sizeof(comm))) return false;
    return c_streq(comm, "sshd") || c_streq(comm, "sshd-session");
}

static bool is_proot_caller(void) {
    char comm[32];
    if (!read_self_comm(comm, sizeof(comm))) return false;
    return c_streq(comm, "proot");
}

static bool append_u32(char *dst, size_t dst_sz, unsigned int v) {
    char tmp[16];
    size_t n = 0;
    do {
        tmp[n++] = (char)('0' + (v % 10u));
        v /= 10u;
    } while (v != 0 && n < sizeof(tmp));
    size_t cur = c_strlen(dst);
    if (cur + n >= dst_sz) return false;
    for (size_t i = 0; i < n; i++) dst[cur + i] = tmp[n - 1 - i];
    dst[cur + n] = '\0';
    return true;
}

static bool is_safe_pw_user(const char *u) {
    if (!u || !u[0]) return false;
    size_t len = 0;
    for (const char *p = u; *p; p++) {
        unsigned char c = (unsigned char)*p;
        if (c <= ' ' || c == 0x7f || c == ':' || c == '/' || c == '\\') return false;
        if (++len > 64) return false;
    }
    return true;
}

static bool has_pw_forbidden_char(const char *s) {
    for (const char *p = s; *p; p++) {
        if (*p == ':' || *p == '\n' || *p == '\r') return true;
    }
    return false;
}

static void mkdir_best_effort(const char *path) {
    int saved = errno;
    (void)direct_syscall(SYS_mkdirat, AT_FDCWD, (long)path, 0700, 0, 0, 0);
    errno = saved;
}

static bool ensure_proot_work_dir(const char *prefix, char *dir_out, size_t dir_sz) {
    c_copy(dir_out, dir_sz, prefix);
    if (!c_append(dir_out, dir_sz, "/tmp")) return false;
    mkdir_best_effort(dir_out);
    if (!c_append(dir_out, dir_sz, "/ghostty-proot")) return false;
    mkdir_best_effort(dir_out);
    return direct_syscall(SYS_faccessat, AT_FDCWD, (long)dir_out, W_OK | X_OK, 0, 0, 0) == 0;
}

/* Synthesize a minimal /etc/passwd for static Linux binaries (e.g. `bk`) when
 * $PREFIX/etc/passwd is missing on fresh installs. Safe inside vfork() children. */
static bool synthesize_proot_passwd(const char *proot_dir, char *const *envp,
                                    const char *prefix, char *out_path, size_t out_sz) {
    c_copy(out_path, out_sz, proot_dir);
    if (!c_append(out_path, out_sz, "/passwd")) return false;

    const char *user = scan_env(envp, "USER");
    if (!is_safe_pw_user(user)) user = scan_env(envp, "LOGNAME");

    char user_buf[65];
    unsigned int uid = (unsigned int)getuid();
    unsigned int gid = (unsigned int)getgid();
    if (!is_safe_pw_user(user)) {
        if (uid == 0) {
            c_copy(user_buf, sizeof(user_buf), "root");
        } else {
            unsigned int sub = uid % 100000u;
            if (sub >= 10000u && sub <= 19999u) {
                c_copy(user_buf, sizeof(user_buf), "u");
                append_u32(user_buf, sizeof(user_buf), uid / 100000u);
                c_append(user_buf, sizeof(user_buf), "_a");
                append_u32(user_buf, sizeof(user_buf), sub - 10000u);
            } else {
                c_copy(user_buf, sizeof(user_buf), "user");
            }
        }
        user = user_buf;
    }

    char home_tr[PATH_MAX];
    const char *home = g_home[0] ? g_home : NULL;
    if (!home) {
        const char *eh = scan_env(envp, "HOME");
        if (eh && eh[0]) home = tr_path(eh, home_tr, sizeof(home_tr));
    }
    if (!home || !home[0] || has_pw_forbidden_char(home)) home = "/";

    char sh_buf[PATH_MAX];
    const char *shell = "/system/bin/sh";
    c_copy(sh_buf, sizeof(sh_buf), prefix);
    if (c_append(sh_buf, sizeof(sh_buf), "/bin/bash") &&
        direct_syscall(SYS_faccessat, AT_FDCWD, (long)sh_buf, X_OK, 0, 0, 0) == 0) {
        shell = sh_buf;
    } else {
        c_copy(sh_buf, sizeof(sh_buf), prefix);
        if (c_append(sh_buf, sizeof(sh_buf), "/bin/sh") &&
            direct_syscall(SYS_faccessat, AT_FDCWD, (long)sh_buf, X_OK, 0, 0, 0) == 0) {
            shell = sh_buf;
        }
    }

    char line[PATH_MAX + 256];
    line[0] = '\0';
    if (!c_append(line, sizeof(line), user) ||
        !c_append(line, sizeof(line), ":x:") ||
        !append_u32(line, sizeof(line), uid) ||
        !c_append(line, sizeof(line), ":") ||
        !append_u32(line, sizeof(line), gid) ||
        !c_append(line, sizeof(line), "::") ||
        !c_append(line, sizeof(line), home) ||
        !c_append(line, sizeof(line), ":") ||
        !c_append(line, sizeof(line), shell) ||
        !c_append(line, sizeof(line), "\n")) {
        return false;
    }

    char tmp_path[PATH_MAX + 32];
    c_copy(tmp_path, sizeof(tmp_path), out_path);
    if (!c_append(tmp_path, sizeof(tmp_path), ".") ||
        !append_u32(tmp_path, sizeof(tmp_path), (unsigned int)getpid())) {
        return false;
    }

    int saved = errno;
    int fd = (int)direct_syscall(SYS_openat, AT_FDCWD, (long)tmp_path,
                                 O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW,
                                 0600, 0, 0);
    if (fd < 0) { errno = saved; return false; }
    size_t len = c_strlen(line);
    size_t off = 0;
    while (off < len) {
        ssize_t w = (ssize_t)direct_syscall(SYS_write, fd, (long)(line + off), (long)(len - off), 0, 0, 0);
        if (w <= 0) {
            direct_syscall(SYS_close, fd, 0, 0, 0, 0, 0);
            direct_syscall(SYS_unlinkat, AT_FDCWD, (long)tmp_path, 0, 0, 0, 0);
            errno = saved;
            return false;
        }
        off += (size_t)w;
    }
    direct_syscall(SYS_close, fd, 0, 0, 0, 0, 0);

    long rr = -1;
#ifdef SYS_renameat
    rr = direct_syscall(SYS_renameat, AT_FDCWD, (long)tmp_path, AT_FDCWD, (long)out_path, 0, 0);
#elif defined(SYS_renameat2)
    rr = direct_syscall(SYS_renameat2, AT_FDCWD, (long)tmp_path, AT_FDCWD, (long)out_path, 0, 0);
#endif
    if (rr < 0) {
        direct_syscall(SYS_unlinkat, AT_FDCWD, (long)tmp_path, 0, 0, 0, 0);
        errno = saved;
        return false;
    }
    errno = saved;
    return true;
}

/* Ensure GHOSTTY_IN_PROOT=1 and relocated PROOT_TMP_DIR/PROOT_LOADER/PROOT_LOADER_32
 * are set when launching Termux's proot (which hardcodes /data/data/com.termux/...). */
static char *const *build_proot_env(char *const *envp,
                                    char *tmp_env_buf, size_t tmp_env_sz,
                                    char *loader_env_buf, size_t loader_env_sz,
                                    char *loader32_env_buf, size_t loader32_env_sz,
                                    char **stack_env, size_t stack_cap,
                                    char ***heap_mmap_out, size_t *mmap_sz_out) {
    static char kInProot[] = "GHOSTTY_IN_PROOT=1";
    *heap_mmap_out = NULL;
    *mmap_sz_out = 0;

    bool has_in_proot = false, has_tmp = false, has_loader = false, has_loader32 = false;
    size_t count = 0;
    if (envp) {
        while (envp[count] != NULL) {
            const char *e = envp[count++];
            if (c_starts(e, "GHOSTTY_IN_PROOT=", 17) && e[17] != '\0') has_in_proot = true;
            else if (c_starts(e, "PROOT_TMP_DIR=", 14) && e[14] != '\0') has_tmp = true;
            else if (c_starts(e, "PROOT_LOADER=", 13) && e[13] != '\0') has_loader = true;
            else if (c_starts(e, "PROOT_LOADER_32=", 16) && e[16] != '\0') has_loader32 = true;
        }
    }

    char *add_tmp = NULL, *add_loader = NULL, *add_loader32 = NULL;
    if (g_prefix[0]) {
        char probe[PATH_MAX];
        if (!has_tmp) {
            c_copy(probe, sizeof(probe), g_prefix);
            if (c_append(probe, sizeof(probe), "/tmp")) {
                mkdir_best_effort(probe);
                c_copy(tmp_env_buf, tmp_env_sz, "PROOT_TMP_DIR=");
                if (c_append(tmp_env_buf, tmp_env_sz, probe)) add_tmp = tmp_env_buf;
            }
        }
        if (!has_loader) {
            c_copy(probe, sizeof(probe), g_prefix);
            if (c_append(probe, sizeof(probe), "/libexec/proot/loader") &&
                direct_syscall(SYS_faccessat, AT_FDCWD, (long)probe, X_OK, 0, 0, 0) == 0) {
                c_copy(loader_env_buf, loader_env_sz, "PROOT_LOADER=");
                if (c_append(loader_env_buf, loader_env_sz, probe)) add_loader = loader_env_buf;
            }
        }
        if (!has_loader32) {
            c_copy(probe, sizeof(probe), g_prefix);
            if (c_append(probe, sizeof(probe), "/libexec/proot/loader32") &&
                direct_syscall(SYS_faccessat, AT_FDCWD, (long)probe, X_OK, 0, 0, 0) == 0) {
                c_copy(loader32_env_buf, loader32_env_sz, "PROOT_LOADER_32=");
                if (c_append(loader32_env_buf, loader32_env_sz, probe)) add_loader32 = loader32_env_buf;
            }
        }
    }

    size_t extras = (has_in_proot ? 0 : 1) + (add_tmp ? 1 : 0) + (add_loader ? 1 : 0) + (add_loader32 ? 1 : 0);
    if (extras == 0) return envp;

    char **dst = stack_env;
    if (count + extras + 1 > stack_cap) {
        size_t bytes = (count + extras + 1) * sizeof(char *);
        void *m = mmap(NULL, bytes, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (m == MAP_FAILED) return envp;
        dst = (char **)m;
        *heap_mmap_out = dst;
        *mmap_sz_out = bytes;
    }

    size_t out_i = 0;
    for (size_t i = 0; i < count; i++) {
        char *e = envp[i];
        if ((add_tmp && c_streq(e, "PROOT_TMP_DIR=")) ||
            (add_loader && c_streq(e, "PROOT_LOADER=")) ||
            (add_loader32 && c_streq(e, "PROOT_LOADER_32=")) ||
            (!has_in_proot && c_streq(e, "GHOSTTY_IN_PROOT="))) {
            continue;
        }
        dst[out_i++] = e;
    }
    if (!has_in_proot) dst[out_i++] = kInProot;
    if (add_tmp) dst[out_i++] = add_tmp;
    if (add_loader) dst[out_i++] = add_loader;
    if (add_loader32) dst[out_i++] = add_loader32;
    dst[out_i] = NULL;
    return dst;
}

static bool has_our_so_in_preload(const char *val) {
    if (!val) return false;
    const char *p = val;
    while (*p) {
        while (*p == ':' || *p == ' ') p++;
        if (!*p) break;
        const char *start = p;
        while (*p && *p != ':' && *p != ' ') p++;
        if (is_our_so_token(start, (size_t)(p - start))) return true;
    }
    return false;
}

/* OpenSSH sshd/sshd-session rebuilds child env from scratch, replacing LD_PRELOAD with
 * libtermux-exec-ld-preload.so and resetting HOME to /data/data/com.termux/files/home.
 * Restore Ghostty's compat shim & HOME for non-system child processes (e.g. login shell). */
static char *const *build_sshd_child_env(char *const *envp,
                                         char *preload_buf, size_t preload_sz,
                                         char *compat_buf, size_t compat_sz,
                                         char *home_buf, size_t home_sz,
                                         char **stack_env, size_t stack_cap,
                                         char ***heap_mmap_out, size_t *mmap_sz_out) {
    *heap_mmap_out = NULL;
    *mmap_sz_out = 0;
    if (!envp || !g_active || !g_compat_so[0]) return envp;

    size_t count = 0;
    bool has_preload = false, has_compat_var = false, need_home_fix = false;
    while (envp[count] != NULL) {
        const char *e = envp[count++];
        if (c_starts(e, "LD_PRELOAD=", 11)) {
            if (has_our_so_in_preload(e + 11)) has_preload = true;
        } else if (c_starts(e, "GHOSTTY_COMPAT_SO=", 18)) {
            has_compat_var = true;
        } else if (c_starts(e, "HOME=", 5) && maybe_termux_path(e + 5)) {
            need_home_fix = true;
        }
    }
    if (has_preload && has_compat_var && !need_home_fix) return envp;

    char **dst = stack_env;
    if (count + 3 > stack_cap) {
        size_t bytes = (count + 3) * sizeof(char *);
        void *m = mmap(NULL, bytes, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (m == MAP_FAILED) return envp;
        dst = (char **)m;
        *heap_mmap_out = dst;
        *mmap_sz_out = bytes;
    }

    c_copy(preload_buf, preload_sz, "LD_PRELOAD=");
    c_append(preload_buf, preload_sz, g_compat_so);
    c_copy(compat_buf, compat_sz, "GHOSTTY_COMPAT_SO=");
    c_append(compat_buf, compat_sz, g_compat_so);

    bool wrote_preload = false;
    size_t out_i = 0;
    for (size_t i = 0; i < count; i++) {
        char *e = envp[i];
        if (c_starts(e, "LD_PRELOAD=", 11)) {
            if (has_preload) {
                dst[out_i++] = e;
            } else {
                dst[out_i++] = preload_buf;
                wrote_preload = true;
            }
            continue;
        }
        if (c_starts(e, "HOME=", 5) && maybe_termux_path(e + 5)) {
            char tbuf[PATH_MAX];
            const char *nh = tr_path(e + 5, tbuf, sizeof(tbuf));
            c_copy(home_buf, home_sz, "HOME=");
            c_append(home_buf, home_sz, nh);
            dst[out_i++] = home_buf;
            continue;
        }
        dst[out_i++] = e;
    }
    if (!has_preload && !wrote_preload) dst[out_i++] = preload_buf;
    if (!has_compat_var) dst[out_i++] = compat_buf;
    dst[out_i] = NULL;
    return dst;
}

static int execve_core(const char *path, char *const argv[], char *const envp[], bool use_spawn,
                       pid_t *pid_out, const ghostty_psfa_t *fa, const ghostty_psa_t *attr) {
    ensure_init();
    fn_execve_t rexec = real_execve();
    if (!use_spawn && !rexec) { errno = ENOSYS; return -1; }

    char pbuf[PATH_MAX];
    const char *cur_path = tr_path(path, pbuf, sizeof(pbuf));

    /* Resolve up to MAX_SHEBANG_DEPTH layers of #! scripts */
    char depth_paths[MAX_SHEBANG_DEPTH + 1][PATH_MAX];
    char depth_optargs[MAX_SHEBANG_DEPTH][256];
    bool depth_has_opt[MAX_SHEBANG_DEPTH];
    int depth_count = 0;

    char exec_buf[PATH_MAX];
    c_copy(exec_buf, sizeof(exec_buf), cur_path);

    for (int d = 0; d < MAX_SHEBANG_DEPTH; d++) {
        ShebangInfo sb;
        int pr = probe_shebang(exec_buf, &sb);
        if (pr < 0) {
            return use_spawn ? errno : -1;
        }
        if (pr == 0) break;
        if (d == MAX_SHEBANG_DEPTH - 1) {
            errno = ELOOP;
            return use_spawn ? ELOOP : -1;
        }
        c_copy(depth_paths[depth_count], sizeof(depth_paths[depth_count]), exec_buf);
        depth_has_opt[depth_count] = sb.has_optarg;
        if (sb.has_optarg) c_copy(depth_optargs[depth_count], sizeof(depth_optargs[depth_count]), sb.optarg);
        depth_count++;
        c_copy(exec_buf, sizeof(exec_buf), sb.interp);
    }

    /* Rebuild argv only if any shebang layer was rewritten */
    char *stack_argv[MAX_ARGV_STACK];
    char **final_argv = (char **)argv;
    char **mmap_argv = NULL;
    size_t mmap_argv_sz = 0;
    if (depth_count > 0) {
        size_t orig_argc = 0;
        if (argv) {
            while (argv[orig_argc] != NULL) orig_argc++;
        }
        size_t prefix_args = 1; /* final interpreter */
        for (int i = depth_count - 1; i >= 0; i--) {
            if (depth_has_opt[i]) prefix_args++;
            prefix_args++; /* script path */
        }
        size_t tail = orig_argc > 0 ? orig_argc - 1 : 0;
        size_t total = prefix_args + tail + 1;
        char **out_argv = stack_argv;
        if (total > MAX_ARGV_STACK) {
            mmap_argv_sz = total * sizeof(char *);
            void *m = mmap(NULL, mmap_argv_sz, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
            if (m != MAP_FAILED) { out_argv = (char **)m; mmap_argv = out_argv; }
        }
        size_t ai = 0;
        out_argv[ai++] = exec_buf;
        for (int i = depth_count - 1; i >= 0; i--) {
            if (depth_has_opt[i]) out_argv[ai++] = depth_optargs[i];
            out_argv[ai++] = depth_paths[i];
        }
        for (size_t k = 1; k < orig_argc; k++) out_argv[ai++] = argv[k];
        out_argv[ai] = NULL;
        final_argv = out_argv;
    }

    /* Strip LD_PRELOAD & Termux LD_LIBRARY_PATH on system / su / foreign ELF targets */
    char resolved_exec[PATH_MAX];
    follow_symlinks_bounded(exec_buf, resolved_exec, sizeof(resolved_exec));
    bool clear_all = is_su_binary(exec_buf) || is_su_binary(resolved_exec)
        || (depth_count == 0 && is_su_binary(path));
    bool strip_shim = clear_all
        || is_system_path(exec_buf)
        || is_system_path(resolved_exec)
        || is_foreign_elf(resolved_exec);

    char preload_buf[PATH_MAX];
    char compat_buf[PATH_MAX];
    char home_buf[PATH_MAX];
    char *stack_env[MAX_ENV_STACK];
    char **mmap_env = NULL;
    size_t mmap_env_sz = 0;
    char *const *final_env = envp;

    /* Automatically wrap statically linked Linux ELFs (e.g. CGO_ENABLED=0 Go binaries like `bk`)
     * with `proot -b $PREFIX/etc/resolv.conf:/etc/resolv.conf` when $PREFIX/bin/proot is installed,
     * fixing DNS lookups, /etc/passwd, /dev/shm, and TLS CA resolution without root. */
    char proot_bin[PATH_MAX];
    char proot_bind_resolv[PATH_MAX + 32];
    char proot_bind_passwd[PATH_MAX + 48];
    char proot_bind_cert[PATH_MAX + 64];
    char proot_bind_shm[PATH_MAX + 48];
    char **proot_mmap_argv = NULL;
    size_t proot_mmap_argv_sz = 0;
    char *proot_stack_argv[MAX_ARGV_STACK];
    char proot_exec_target[PATH_MAX];
    bool wrapped_proot = false;

    if (g_active && g_prefix[0] &&
        !clear_all &&
        !is_system_path(exec_buf) && !is_system_path(resolved_exec) &&
        !is_proot_binary(exec_buf) && !is_proot_binary(resolved_exec) &&
        !is_proot_caller() &&
        scan_env(envp ? envp : environ, "GHOSTTY_NO_AUTO_PROOT") == NULL &&
        scan_env(envp ? envp : environ, "GHOSTTY_IN_PROOT") == NULL &&
        is_static_elf(resolved_exec)) {
        char probe[PATH_MAX];
        c_copy(proot_bin, sizeof(proot_bin), g_prefix);
        c_copy(probe, sizeof(probe), g_prefix);
        if (c_append(proot_bin, sizeof(proot_bin), "/bin/proot") &&
            c_append(probe, sizeof(probe), "/etc/resolv.conf") &&
            direct_syscall(SYS_faccessat, AT_FDCWD, (long)proot_bin, X_OK, 0, 0, 0) == 0 &&
            direct_syscall(SYS_faccessat, AT_FDCWD, (long)probe, R_OK, 0, 0, 0) == 0) {
            c_copy(proot_bind_resolv, sizeof(proot_bind_resolv), probe);
            c_append(proot_bind_resolv, sizeof(proot_bind_resolv), ":/etc/resolv.conf");

            char proot_work_dir[PATH_MAX];
            bool have_work_dir = ensure_proot_work_dir(g_prefix, proot_work_dir, sizeof(proot_work_dir));

            bool bind_pw = false;
            c_copy(probe, sizeof(probe), g_prefix);
            if (c_append(probe, sizeof(probe), "/etc/passwd") &&
                direct_syscall(SYS_faccessat, AT_FDCWD, (long)probe, R_OK, 0, 0, 0) == 0) {
                c_copy(proot_bind_passwd, sizeof(proot_bind_passwd), probe);
                c_append(proot_bind_passwd, sizeof(proot_bind_passwd), ":/etc/passwd");
                bind_pw = true;
            } else if (have_work_dir &&
                       synthesize_proot_passwd(proot_work_dir, envp ? envp : environ, g_prefix, probe, sizeof(probe))) {
                c_copy(proot_bind_passwd, sizeof(proot_bind_passwd), probe);
                c_append(proot_bind_passwd, sizeof(proot_bind_passwd), ":/etc/passwd");
                bind_pw = true;
            }

            bool bind_ca = false;
            c_copy(probe, sizeof(probe), g_prefix);
            if (c_append(probe, sizeof(probe), "/etc/tls/cert.pem") &&
                direct_syscall(SYS_faccessat, AT_FDCWD, (long)probe, R_OK, 0, 0, 0) == 0) {
                c_copy(proot_bind_cert, sizeof(proot_bind_cert), probe);
                c_append(proot_bind_cert, sizeof(proot_bind_cert), ":/etc/ssl/certs/ca-certificates.crt");
                bind_ca = true;
            }

            bool bind_shm = false;
            if (have_work_dir &&
                direct_syscall(SYS_faccessat, AT_FDCWD, (long)"/dev/shm", F_OK, 0, 0, 0) != 0) {
                c_copy(probe, sizeof(probe), proot_work_dir);
                if (c_append(probe, sizeof(probe), "/shm")) {
                    mkdir_best_effort(probe);
                    if (direct_syscall(SYS_faccessat, AT_FDCWD, (long)probe, W_OK | X_OK, 0, 0, 0) == 0) {
                        c_copy(proot_bind_shm, sizeof(proot_bind_shm), probe);
                        c_append(proot_bind_shm, sizeof(proot_bind_shm), ":/dev/shm");
                        bind_shm = true;
                    }
                }
            }

            size_t orig_argc = 0;
            if (final_argv) {
                while (final_argv[orig_argc] != NULL) orig_argc++;
            }
            size_t extra = 3 + (bind_pw ? 2 : 0) + (bind_ca ? 2 : 0) + (bind_shm ? 2 : 0) + 1;
            size_t tail = orig_argc > 0 ? orig_argc - 1 : 0;
            size_t total = extra + tail + 1;
            char **out_argv = proot_stack_argv;
            if (total > MAX_ARGV_STACK) {
                proot_mmap_argv_sz = total * sizeof(char *);
                void *m = mmap(NULL, proot_mmap_argv_sz, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
                if (m != MAP_FAILED) { out_argv = (char **)m; proot_mmap_argv = out_argv; }
            }
            c_copy(proot_exec_target, sizeof(proot_exec_target), exec_buf);
            size_t ai = 0;
            out_argv[ai++] = proot_bin;
            out_argv[ai++] = "-b";
            out_argv[ai++] = proot_bind_resolv;
            if (bind_pw) {
                out_argv[ai++] = "-b";
                out_argv[ai++] = proot_bind_passwd;
            }
            if (bind_ca) {
                out_argv[ai++] = "-b";
                out_argv[ai++] = proot_bind_cert;
            }
            if (bind_shm) {
                out_argv[ai++] = "-b";
                out_argv[ai++] = proot_bind_shm;
            }
            out_argv[ai++] = proot_exec_target;
            for (size_t k = 1; k < orig_argc; k++) out_argv[ai++] = final_argv[k];
            out_argv[ai] = NULL;
            final_argv = out_argv;
            c_copy(exec_buf, sizeof(exec_buf), proot_bin);
            final_env = build_proot_env(envp,
                                        preload_buf, sizeof(preload_buf),
                                        compat_buf, sizeof(compat_buf),
                                        home_buf, sizeof(home_buf),
                                        stack_env, MAX_ENV_STACK, &mmap_env, &mmap_env_sz);
            wrapped_proot = true;
        }
    }

    if (!wrapped_proot) {
        if (strip_shim && envp != NULL) {
            final_env = build_stripped_env(envp, clear_all, preload_buf, sizeof(preload_buf),
                                           stack_env, MAX_ENV_STACK, &mmap_env, &mmap_env_sz);
        } else if (!strip_shim && g_active && g_prefix[0] &&
                   (is_proot_main_binary(exec_buf) || is_proot_main_binary(resolved_exec))) {
            final_env = build_proot_env(envp,
                                        preload_buf, sizeof(preload_buf),
                                        compat_buf, sizeof(compat_buf),
                                        home_buf, sizeof(home_buf),
                                        stack_env, MAX_ENV_STACK, &mmap_env, &mmap_env_sz);
        } else if (!strip_shim && envp != NULL && is_sshd_caller()) {
            final_env = build_sshd_child_env(envp, preload_buf, sizeof(preload_buf),
                                             compat_buf, sizeof(compat_buf),
                                             home_buf, sizeof(home_buf),
                                             stack_env, MAX_ENV_STACK, &mmap_env, &mmap_env_sz);
        }
    }

    int ret;
    /* Never hold t_in_shim++ across execve/posix_spawn: in a vfork() child sharing parent memory,
     * a successful execve never executes the decrement, permanently disabling the shim on parent! */
    if (use_spawn) {
        fn_posix_spawn_t rspawn = real_posix_spawn();
        ret = rspawn ? rspawn(pid_out, exec_buf, fa, attr, final_argv, final_env) : ENOSYS;
    } else {
        (void)rexec;
        ret = (int)direct_syscall(SYS_execve, (long)exec_buf, (long)final_argv, (long)final_env, 0, 0, 0);
    }

    int saved = errno;
    if (proot_mmap_argv) munmap(proot_mmap_argv, proot_mmap_argv_sz);
    if (mmap_argv) munmap(mmap_argv, mmap_argv_sz);
    if (mmap_env) munmap(mmap_env, mmap_env_sz);
    errno = saved;
    return ret;
}

static int find_in_path_and_exec(const char *file, char *const argv[], char *const envp[],
                                 bool use_spawn, pid_t *pid_out,
                                 const ghostty_psfa_t *fa, const ghostty_psa_t *attr) {
    if (!file || !file[0]) {
        errno = ENOENT;
        return use_spawn ? ENOENT : -1;
    }
    if (strchr(file, '/') != NULL) {
        return execve_core(file, argv, envp, use_spawn, pid_out, fa, attr);
    }
    const char *path_env = scan_env(envp ? envp : environ, "PATH");
    if (!path_env || !path_env[0]) path_env = "/system/bin";

    bool got_eacces = false;
    const char *p = path_env;
    while (1) {
        const char *colon = strchr(p, ':');
        size_t dlen = colon ? (size_t)(colon - p) : c_strlen(p);
        char cand[PATH_MAX];
        if (dlen == 0) {
            c_copy(cand, sizeof(cand), ".");
        } else {
            c_copy_n(cand, sizeof(cand), p, dlen);
        }
        if (c_append(cand, sizeof(cand), "/") && c_append(cand, sizeof(cand), file)) {
            int r = execve_core(cand, argv, envp, use_spawn, pid_out, fa, attr);
            if (use_spawn) {
                if (r == 0) return 0;
                if (r == EACCES) got_eacces = true;
                else if (r != ENOENT && r != ENOTDIR) return r;
            } else {
                if (errno == EACCES) got_eacces = true;
                else if (errno != ENOENT && errno != ENOTDIR) return -1;
            }
        }
        if (!colon) break;
        p = colon + 1;
    }
    int err = got_eacces ? EACCES : ENOENT;
    errno = err;
    return use_spawn ? err : -1;
}

EXPORT int execve(const char *path, char *const argv[], char *const envp[]) {
    if (t_in_shim > 0) {
        fn_execve_t fn = real_execve();
        return fn ? fn(path, argv, envp) : -1;
    }
    return execve_core(path, argv, envp, false, NULL, NULL, NULL);
}

EXPORT int execv(const char *path, char *const argv[]) {
    return execve(path, argv, environ);
}

EXPORT int execvpe(const char *file, char *const argv[], char *const envp[]) {
    return find_in_path_and_exec(file, argv, envp, false, NULL, NULL, NULL);
}

EXPORT int execvp(const char *file, char *const argv[]) {
    return execvpe(file, argv, environ);
}

static int exec_va(const char *path, const char *arg0, va_list ap, bool use_path, bool has_envp) {
    char *stack_argv[MAX_ARGV_STACK];
    size_t count = 1;
    stack_argv[0] = (char *)arg0;
    while (count + 1 < MAX_ARGV_STACK) {
        char *a = va_arg(ap, char *);
        stack_argv[count++] = a;
        if (a == NULL) break;
    }
    if (stack_argv[count - 1] != NULL) { errno = E2BIG; return -1; }
    char *const *envp = has_envp ? va_arg(ap, char *const *) : environ;
    return use_path ? execvpe(path, stack_argv, envp) : execve(path, stack_argv, envp);
}

EXPORT int execl(const char *path, const char *arg0, ...) {
    va_list ap;
    va_start(ap, arg0);
    int r = exec_va(path, arg0, ap, false, false);
    va_end(ap);
    return r;
}

EXPORT int execlp(const char *file, const char *arg0, ...) {
    va_list ap;
    va_start(ap, arg0);
    int r = exec_va(file, arg0, ap, true, false);
    va_end(ap);
    return r;
}

EXPORT int execle(const char *path, const char *arg0, ...) {
    va_list ap;
    va_start(ap, arg0);
    int r = exec_va(path, arg0, ap, false, true);
    va_end(ap);
    return r;
}

EXPORT int fexecve(int fd, char *const argv[], char *const envp[]) {
    fn_fexecve_t fn = real_fexecve();
    if (!fn) { errno = ENOSYS; return -1; }
    if (t_in_shim > 0) return fn(fd, argv, envp);

    char target[PATH_MAX];
    ssize_t rl = readlink_fd_raw(fd, target, sizeof(target) - 1);
    if (rl > 0) {
        target[rl] = '\0';
        if (is_system_path(target) || is_su_binary(target) || is_foreign_elf(target)) {
            char preload_buf[PATH_MAX];
            char *stack_env[MAX_ENV_STACK];
            char **mmap_env = NULL;
            size_t mmap_env_sz = 0;
            char *const *final_env = build_stripped_env(
                envp, is_su_binary(target), preload_buf, sizeof(preload_buf),
                stack_env, MAX_ENV_STACK, &mmap_env, &mmap_env_sz);
            int r = fn(fd, argv, final_env);
            int saved = errno;
            if (mmap_env) munmap(mmap_env, mmap_env_sz);
            errno = saved;
            return r;
        }
    }
    return fn(fd, argv, envp);
}

EXPORT int posix_spawn(pid_t *pid, const char *path,
                       const ghostty_psfa_t *file_actions,
                       const ghostty_psa_t *attrp,
                       char *const argv[], char *const envp[]) {
    if (t_in_shim > 0) {
        fn_posix_spawn_t fn = real_posix_spawn();
        return fn ? fn(pid, path, file_actions, attrp, argv, envp) : ENOSYS;
    }
    return execve_core(path, argv, envp, true, pid, file_actions, attrp);
}

EXPORT int posix_spawnp(pid_t *pid, const char *file,
                        const ghostty_psfa_t *file_actions,
                        const ghostty_psa_t *attrp,
                        char *const argv[], char *const envp[]) {
    if (t_in_shim > 0) {
        fn_posix_spawnp_t fn = real_posix_spawnp();
        return fn ? fn(pid, file, file_actions, attrp, argv, envp) : ENOSYS;
    }
    return find_in_path_and_exec(file, argv, envp, true, pid, file_actions, attrp);
}

EXPORT int posix_spawn_file_actions_addopen(ghostty_psfa_t *fa, int fildes,
                                            const char *path, int oflag, mode_t mode) {
    fn_posix_spawn_file_actions_addopen_t fn = real_posix_spawn_file_actions_addopen();
    if (!fn) return ENOSYS;
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(fa, fildes, path, oflag, mode);
    char buf[PATH_MAX];
    return fn(fa, fildes, tr_path(path, buf, sizeof(buf)), oflag, mode);
}

EXPORT int posix_spawn_file_actions_addchdir_np(ghostty_psfa_t *fa, const char *path) {
    fn_posix_spawn_file_actions_addchdir_np_t fn = real_posix_spawn_file_actions_addchdir_np();
    if (!fn) return ENOSYS;
    if (t_in_shim > 0 || !maybe_termux_path(path)) return fn(fa, path);
    char buf[PATH_MAX];
    return fn(fa, tr_path(path, buf, sizeof(buf)));
}

EXPORT int system(const char *command) {
    fn_system_t fn = real_system();
    if (!fn) { errno = ENOSYS; return -1; }
    return fn(command);
}

EXPORT FILE *popen(const char *command, const char *type) {
    fn_popen_t fn = real_popen();
    if (!fn) { errno = ENOSYS; return NULL; }
    return fn(command, type);
}

/* --- K. Generic syscall() interceptor (Zig/Bun/Rust/Go direct libc syscall() callers) --- */

EXPORT long syscall(long number, ...) {
    va_list ap;
    va_start(ap, number);
    long a1 = va_arg(ap, long);
    long a2 = va_arg(ap, long);
    long a3 = va_arg(ap, long);
    long a4 = va_arg(ap, long);
    long a5 = va_arg(ap, long);
    long a6 = va_arg(ap, long);
    va_end(ap);

    /* Never touch TLS (t_in_shim) or dlsym here: bionic emutls/pthread/dlsym can invoke syscall(). */
    if (__builtin_expect(atomic_load_explicit(&g_cfg_state, memory_order_acquire) != 2, 0)) {
        return direct_syscall(number, a1, a2, a3, a4, a5, a6);
    }

    switch (number) {
#ifdef SYS_statx
        case SYS_statx:
#endif
#ifdef SYS_openat
        case SYS_openat:
#endif
#ifdef SYS_newfstatat
        case SYS_newfstatat:
#endif
#ifdef SYS_fstatat64
        case SYS_fstatat64:
#endif
#ifdef SYS_faccessat
        case SYS_faccessat:
#endif
#ifdef SYS_faccessat2
        case SYS_faccessat2:
#endif
#ifdef SYS_mkdirat
        case SYS_mkdirat:
#endif
#ifdef SYS_unlinkat
        case SYS_unlinkat:
#endif
#ifdef SYS_fchmodat
        case SYS_fchmodat:
#endif
#ifdef SYS_fchmodat2
        case SYS_fchmodat2:
#endif
#ifdef SYS_fchownat
        case SYS_fchownat:
#endif
#ifdef SYS_utimensat
        case SYS_utimensat:
#endif
#ifdef SYS_mknodat
        case SYS_mknodat:
#endif
#ifdef SYS_futimesat
        case SYS_futimesat:
#endif
        {
            const char *p = (const char *)a2;
            if (!maybe_termux_path(p)) return direct_syscall(number, a1, a2, a3, a4, a5, a6);
            char buf[PATH_MAX];
            const char *tp = tr_path_at((int)a1, p, buf, sizeof(buf));
            return direct_syscall(number, a1, (long)tp, a3, a4, a5, a6);
        }

#ifdef SYS_readlinkat
        case SYS_readlinkat: {
            const char *p = (const char *)a2;
            char buf[PATH_MAX];
            const char *tp = maybe_termux_path(p) ? tr_path_at((int)a1, p, buf, sizeof(buf)) : p;
            long r = direct_syscall(number, a1, (long)tp, a3, a4, a5, a6);
            if (r > 0) r = (long)rewrite_readlink_out((ssize_t)r, (char *)a3, (size_t)a4);
            return r;
        }
#endif

#ifdef SYS_symlinkat
        case SYS_symlinkat: {
            const char *tgt = (const char *)a1;
            const char *lnk = (const char *)a3;
            char b1[PATH_MAX], b2[PATH_MAX];
            const char *t1 = maybe_termux_path(tgt) ? tr_path(tgt, b1, sizeof(b1)) : tgt;
            const char *t2 = maybe_termux_path(lnk) ? tr_path_at((int)a2, lnk, b2, sizeof(b2)) : lnk;
            return direct_syscall(number, (long)t1, a2, (long)t2, a4, a5, a6);
        }
#endif

#ifdef SYS_renameat
        case SYS_renameat:
#endif
#ifdef SYS_renameat2
        case SYS_renameat2:
#endif
#ifdef SYS_linkat
        case SYS_linkat:
#endif
        {
            const char *p1 = (const char *)a2;
            const char *p2 = (const char *)a4;
            char b1[PATH_MAX], b2[PATH_MAX];
            const char *t1 = maybe_termux_path(p1) ? tr_path_at((int)a1, p1, b1, sizeof(b1)) : p1;
            const char *t2 = maybe_termux_path(p2) ? tr_path_at((int)a3, p2, b2, sizeof(b2)) : p2;
            return direct_syscall(number, a1, (long)t1, a3, (long)t2, a5, a6);
        }

#ifdef SYS_open
        case SYS_open:
#endif
#ifdef SYS_stat
        case SYS_stat:
#endif
#ifdef SYS_lstat
        case SYS_lstat:
#endif
#ifdef SYS_stat64
        case SYS_stat64:
#endif
#ifdef SYS_lstat64
        case SYS_lstat64:
#endif
#ifdef SYS_access
        case SYS_access:
#endif
#ifdef SYS_mkdir
        case SYS_mkdir:
#endif
#ifdef SYS_rmdir
        case SYS_rmdir:
#endif
#ifdef SYS_unlink
        case SYS_unlink:
#endif
#ifdef SYS_chmod
        case SYS_chmod:
#endif
#ifdef SYS_chown
        case SYS_chown:
#endif
#ifdef SYS_lchown
        case SYS_lchown:
#endif
#ifdef SYS_chdir
        case SYS_chdir:
#endif
#ifdef SYS_chroot
        case SYS_chroot:
#endif
#ifdef SYS_statfs
        case SYS_statfs:
#endif
#ifdef SYS_statfs64
        case SYS_statfs64:
#endif
#ifdef SYS_truncate
        case SYS_truncate:
#endif
#ifdef SYS_truncate64
        case SYS_truncate64:
#endif
#ifdef SYS_mknod
        case SYS_mknod:
#endif
#ifdef SYS_creat
        case SYS_creat:
#endif
#ifdef SYS_utime
        case SYS_utime:
#endif
#ifdef SYS_utimes
        case SYS_utimes:
#endif
        {
            const char *p = (const char *)a1;
            if (!maybe_termux_path(p)) return direct_syscall(number, a1, a2, a3, a4, a5, a6);
            char buf[PATH_MAX];
            const char *tp = tr_path(p, buf, sizeof(buf));
            return direct_syscall(number, (long)tp, a2, a3, a4, a5, a6);
        }

#ifdef SYS_symlink
        case SYS_symlink:
#endif
#ifdef SYS_link
        case SYS_link:
#endif
#ifdef SYS_rename
        case SYS_rename:
#endif
        {
            const char *p1 = (const char *)a1;
            const char *p2 = (const char *)a2;
            char b1[PATH_MAX], b2[PATH_MAX];
            const char *t1 = maybe_termux_path(p1) ? tr_path(p1, b1, sizeof(b1)) : p1;
            const char *t2 = maybe_termux_path(p2) ? tr_path(p2, b2, sizeof(b2)) : p2;
            return direct_syscall(number, (long)t1, (long)t2, a3, a4, a5, a6);
        }

#ifdef SYS_inotify_add_watch
        case SYS_inotify_add_watch: {
            const char *p = (const char *)a2;
            if (!maybe_termux_path(p)) return direct_syscall(number, a1, a2, a3, a4, a5, a6);
            char buf[PATH_MAX];
            const char *tp = tr_path(p, buf, sizeof(buf));
            return direct_syscall(number, a1, (long)tp, a3, a4, a5, a6);
        }
#endif

#ifdef SYS_readlink
        case SYS_readlink: {
            const char *p = (const char *)a1;
            char buf[PATH_MAX];
            const char *tp = maybe_termux_path(p) ? tr_path(p, buf, sizeof(buf)) : p;
            long r = direct_syscall(number, (long)tp, a2, a3, a4, a5, a6);
            if (r > 0) r = (long)rewrite_readlink_out((ssize_t)r, (char *)a2, (size_t)a3);
            return r;
        }
#endif

#ifdef SYS_execve
        case SYS_execve:
            return (long)execve((const char *)a1, (char *const *)a2, (char *const *)a3);
#endif

#ifdef SYS_execveat
        case SYS_execveat: {
            const char *p = (const char *)a2;
            if (!maybe_termux_path(p)) return direct_syscall(number, a1, a2, a3, a4, a5, a6);
            char buf[PATH_MAX];
            const char *tp = tr_path_at((int)a1, p, buf, sizeof(buf));
            return direct_syscall(number, a1, (long)tp, a3, a4, a5, a6);
        }
#endif

        default:
            return direct_syscall(number, a1, a2, a3, a4, a5, a6);
    }
}
