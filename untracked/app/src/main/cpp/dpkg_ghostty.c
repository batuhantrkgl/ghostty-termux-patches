/*
 * dpkg-ghostty: Lightweight, zero-server C dpkg replacement for side-by-side
 * Termux clones (e.g. com.batuhantrkgl.ghostty).
 *
 * Reads standard Termux .deb archives (ar + control.tar.* + data.tar.*),
 * relocates ./data/data/com.termux/files/usr/ into $PREFIX, rewrites
 * hardcoded com.termux shebangs and symlinks, updates var/lib/dpkg/status,
 * and emits --status-fd events compatible with apt.
 */

#define _GNU_SOURCE
#include <dirent.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#define OLD_PREFIX "/data/data/com.termux/files/usr"
#define OLD_HOME   "/data/data/com.termux/files/home"
#define OLD_CACHE  "/data/data/com.termux/cache"

#ifndef ARCH_NAME
#if defined(__aarch64__)
#define ARCH_NAME "aarch64"
#elif defined(__x86_64__)
#define ARCH_NAME "x86_64"
#elif defined(__arm__)
#define ARCH_NAME "arm"
#elif defined(__i386__)
#define ARCH_NAME "i686"
#else
#define ARCH_NAME "aarch64"
#endif
#endif

static char g_prefix[PATH_MAX];
static char g_home[PATH_MAX];
static char g_cache[PATH_MAX];
static char g_admindir[PATH_MAX];
static int  g_status_fd = -1;

static void status_printf(const char *fmt, ...) {
    if (g_status_fd < 0) return;
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    if (n > 0) {
        size_t len = (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1;
        ssize_t ignored = write(g_status_fd, buf, len);
        (void)ignored;
    }
}

static bool mkdirs(const char *path, mode_t mode) {
    char tmp[PATH_MAX];
    int n = snprintf(tmp, sizeof(tmp), "%s", path);
    if (n <= 0 || n >= (int)sizeof(tmp)) return false;
    while (n > 1 && tmp[n - 1] == '/') tmp[--n] = '\0';
    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            if (mkdir(tmp, mode) != 0 && errno != EEXIST) return false;
            *p = '/';
        }
    }
    return mkdir(tmp, mode) == 0 || errno == EEXIST;
}

static void rm_rf(const char *path) {
    struct stat st;
    if (lstat(path, &st) != 0) return;
    if (S_ISDIR(st.st_mode)) {
        DIR *d = opendir(path);
        if (d) {
            struct dirent *ent;
            while ((ent = readdir(d)) != NULL) {
                if (!strcmp(ent->d_name, ".") || !strcmp(ent->d_name, "..")) continue;
                char child[PATH_MAX];
                snprintf(child, sizeof(child), "%s/%s", path, ent->d_name);
                rm_rf(child);
            }
            closedir(d);
        }
        rmdir(path);
    } else {
        unlink(path);
    }
}

static bool replace_prefix(const char *src, char *dst, size_t dst_sz) {
    if (strncmp(src, OLD_PREFIX, strlen(OLD_PREFIX)) == 0) {
        size_t off = strlen(OLD_PREFIX);
        if (src[off] == '\0' || src[off] == '/') {
            snprintf(dst, dst_sz, "%s%s", g_prefix, src + off);
            return true;
        }
    }
    if (strncmp(src, OLD_HOME, strlen(OLD_HOME)) == 0) {
        size_t off = strlen(OLD_HOME);
        if (src[off] == '\0' || src[off] == '/') {
            snprintf(dst, dst_sz, "%s%s", g_home, src + off);
            return true;
        }
    }
    if (strncmp(src, OLD_CACHE, strlen(OLD_CACHE)) == 0) {
        size_t off = strlen(OLD_CACHE);
        if (src[off] == '\0' || src[off] == '/') {
            snprintf(dst, dst_sz, "%s%s", g_cache, src + off);
            return true;
        }
    }
    snprintf(dst, dst_sz, "%s", src);
    return false;
}

/* Write buffer replacing all occurrences of OLD_PREFIX / OLD_HOME / OLD_CACHE. */
static bool write_text_relocated(int out, const char *data, size_t len) {
    const char *olds[3] = { OLD_PREFIX, OLD_HOME, OLD_CACHE };
    const char *news[3] = { g_prefix, g_home, g_cache };
    size_t olen[3] = { strlen(OLD_PREFIX), strlen(OLD_HOME), strlen(OLD_CACHE) };
    size_t nlen[3] = { strlen(g_prefix), strlen(g_home), strlen(g_cache) };

    size_t i = 0;
    size_t chunk_start = 0;
    while (i < len) {
        int matched = -1;
        if (data[i] == '/') {
            for (int k = 0; k < 3; k++) {
                if (i + olen[k] <= len && memcmp(data + i, olds[k], olen[k]) == 0) {
                    matched = k;
                    break;
                }
            }
        }
        if (matched >= 0) {
            if (i > chunk_start) {
                if (write(out, data + chunk_start, i - chunk_start) != (ssize_t)(i - chunk_start))
                    return false;
            }
            if (write(out, news[matched], nlen[matched]) != (ssize_t)nlen[matched])
                return false;
            i += olen[matched];
            chunk_start = i;
        } else {
            i++;
        }
    }
    if (len > chunk_start) {
        if (write(out, data + chunk_start, len - chunk_start) != (ssize_t)(len - chunk_start))
            return false;
    }
    return true;
}

/* Compute $ORIGIN-based relative path from <prefix>/<rel_path> to <prefix>/lib.
 * e.g. bin/git -> "$ORIGIN/../lib", lib/libfoo.so -> "$ORIGIN",
 *      lib/apt/methods/https -> "$ORIGIN/../..", libexec/nvim/nvim -> "$ORIGIN/../../lib". */
static bool compute_origin_lib_rel(const char *rel_path, char *out, size_t out_sz) {
    if (!rel_path || !rel_path[0]) return false;
    while (*rel_path == '/') rel_path++;
    int depth = 0;
    for (const char *p = rel_path; *p; p++) {
        if (*p == '/') depth++;
    }
    if (depth <= 0) return false;
    bool in_lib = (strncmp(rel_path, "lib/", 4) == 0);
    int up = in_lib ? (depth - 1) : depth;
    if (snprintf(out, out_sz, "$ORIGIN") >= (int)out_sz) return false;
    for (int i = 0; i < up; i++) {
        size_t cur = strlen(out);
        if (cur + 4 >= out_sz) return false;
        strcat(out, "/..");
    }
    if (!in_lib) {
        size_t cur = strlen(out);
        if (cur + 5 >= out_sz) return false;
        strcat(out, "/lib");
    }
    return true;
}

typedef struct {
    uint64_t vaddr;
    uint64_t offset;
    uint64_t filesz;
} LoadSeg;

static bool vaddr_to_off(const LoadSeg *segs, int nsegs, uint64_t vaddr, uint64_t *off_out) {
    for (int i = 0; i < nsegs; i++) {
        if (vaddr >= segs[i].vaddr && vaddr < segs[i].vaddr + segs[i].filesz) {
            *off_out = segs[i].offset + (vaddr - segs[i].vaddr);
            return true;
        }
    }
    return false;
}

/* Rebuild colon-separated RUNPATH replacing OLD_PREFIX "/lib" with origin_rep (deduped).
 * Returns false if unchanged or if replacement does not fit in old_len. */
static bool rewrite_runpath_value(const char *old_val, size_t old_len,
                                  const char *origin_rep, char *new_val, size_t new_cap) {
    const char *needle = OLD_PREFIX "/lib";
    size_t nlen = strlen(needle);
    bool changed = false;
    bool emitted_origin = false;
    new_val[0] = '\0';
    size_t pos = 0;
    while (pos <= old_len) {
        const char *start = old_val + pos;
        const char *colon = memchr(start, ':', old_len - pos);
        size_t tlen = colon ? (size_t)(colon - start) : (old_len - pos);
        const char *tok = start;
        size_t tok_len = tlen;
        char sub_buf[512];
        if (tlen == nlen && memcmp(start, needle, nlen) == 0) {
            changed = true;
            if (emitted_origin) {
                tok = NULL;
            } else {
                tok = origin_rep;
                tok_len = strlen(origin_rep);
                emitted_origin = true;
            }
        } else if (tlen > nlen && memcmp(start, needle, nlen) == 0 && start[nlen] == '/') {
            int written = snprintf(sub_buf, sizeof(sub_buf), "%s%.*s",
                                   origin_rep, (int)(tlen - nlen), start + nlen);
            if (written <= 0 || written >= (int)sizeof(sub_buf)) return false;
            changed = true;
            tok = sub_buf;
            tok_len = (size_t)written;
        } else if (tlen == strlen(origin_rep) && memcmp(start, origin_rep, tlen) == 0) {
            emitted_origin = true;
        }
        if (tok && tok_len > 0) {
            size_t cur = strlen(new_val);
            if (cur > 0) {
                if (cur + 1 >= new_cap) return false;
                new_val[cur++] = ':';
                new_val[cur] = '\0';
            }
            if (cur + tok_len >= new_cap) return false;
            memcpy(new_val + cur, tok, tok_len);
            new_val[cur + tok_len] = '\0';
        }
        if (!colon) break;
        pos = (size_t)(colon - old_val) + 1;
    }
    return changed && strlen(new_val) <= old_len;
}

/* Patch DT_RUNPATH / DT_RPATH in-place inside .dynstr to $ORIGIN-relative lib path.
 * Avoids LD_LIBRARY_PATH so system libraries (e.g. libsqlite.so) are never hijacked by Termux libs. */
static bool patch_elf_runpath(const char *path, const char *rel_path, mode_t mode) {
    char origin_rep[256];
    if (!compute_origin_lib_rel(rel_path, origin_rep, sizeof(origin_rep))) return false;

    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size < 64) {
        close(fd);
        return false;
    }
    uint64_t fsz = (uint64_t)st.st_size;
    bool is_hardlinked = (st.st_nlink > 1);
    unsigned char ehdr[64];
    if (read(fd, ehdr, 64) != 64 || memcmp(ehdr, "\x7f""ELF", 4) != 0 || ehdr[EI_DATA] != ELFDATA2LSB) {
        close(fd);
        return false;
    }

    int eiclass = ehdr[EI_CLASS];
    uint64_t phoff = 0, dyn_off = 0, dyn_sz = 0;
    uint16_t phentsz = 0, phnum = 0;
    if (eiclass == ELFCLASS64) {
        const Elf64_Ehdr *eh = (const Elf64_Ehdr *)ehdr;
        phoff = eh->e_phoff; phentsz = eh->e_phentsize; phnum = eh->e_phnum;
    } else if (eiclass == ELFCLASS32) {
        const Elf32_Ehdr *eh = (const Elf32_Ehdr *)ehdr;
        phoff = eh->e_phoff; phentsz = eh->e_phentsize; phnum = eh->e_phnum;
    } else {
        close(fd);
        return false;
    }
    if (phnum == 0 || phnum > 128 || phoff + (uint64_t)phnum * phentsz > fsz) {
        close(fd);
        return false;
    }

    LoadSeg segs[64];
    int nsegs = 0;
    for (uint16_t i = 0; i < phnum; i++) {
        unsigned char phbuf[64];
        if (phentsz > sizeof(phbuf) || pread(fd, phbuf, phentsz, (off_t)(phoff + (uint64_t)i * phentsz)) != phentsz) {
            close(fd);
            return false;
        }
        uint32_t ptype = 0;
        uint64_t poff = 0, pvaddr = 0, pfilesz = 0;
        if (eiclass == ELFCLASS64) {
            const Elf64_Phdr *ph = (const Elf64_Phdr *)phbuf;
            ptype = ph->p_type; poff = ph->p_offset; pvaddr = ph->p_vaddr; pfilesz = ph->p_filesz;
        } else {
            const Elf32_Phdr *ph = (const Elf32_Phdr *)phbuf;
            ptype = ph->p_type; poff = ph->p_offset; pvaddr = ph->p_vaddr; pfilesz = ph->p_filesz;
        }
        if (ptype == PT_LOAD && nsegs < 64) {
            segs[nsegs].vaddr = pvaddr;
            segs[nsegs].offset = poff;
            segs[nsegs].filesz = pfilesz;
            nsegs++;
        } else if (ptype == PT_DYNAMIC && dyn_sz == 0) {
            dyn_off = poff;
            dyn_sz = pfilesz;
        }
    }
    if (dyn_sz == 0 || dyn_off + dyn_sz > fsz || dyn_sz > 1024 * 1024) {
        close(fd);
        return false;
    }

    unsigned char *dyn = malloc((size_t)dyn_sz);
    if (!dyn) { close(fd); return false; }
    if (pread(fd, dyn, (size_t)dyn_sz, (off_t)dyn_off) != (ssize_t)dyn_sz) {
        free(dyn); close(fd); return false;
    }

    uint64_t strtab_vaddr = 0, strsz = 0;
    uint64_t rp_offs[8];
    int nrp = 0;
    uint64_t other_offs[256];
    int nother = 0;
    size_t ent_sz = (eiclass == ELFCLASS64) ? sizeof(Elf64_Dyn) : sizeof(Elf32_Dyn);
    for (size_t o = 0; o + ent_sz <= (size_t)dyn_sz; o += ent_sz) {
        int64_t tag = 0;
        uint64_t val = 0;
        if (eiclass == ELFCLASS64) {
            const Elf64_Dyn *d = (const Elf64_Dyn *)(dyn + o);
            tag = d->d_tag; val = d->d_un.d_val;
        } else {
            const Elf32_Dyn *d = (const Elf32_Dyn *)(dyn + o);
            tag = d->d_tag; val = d->d_un.d_val;
        }
        if (tag == DT_NULL) break;
        if (tag == DT_STRTAB) strtab_vaddr = val;
        else if (tag == DT_STRSZ) strsz = val;
        else if ((tag == DT_RUNPATH || tag == DT_RPATH) && nrp < 8) rp_offs[nrp++] = val;
        else if ((tag == DT_NEEDED || tag == DT_SONAME) && nother < 256) other_offs[nother++] = val;
    }
    free(dyn);

    uint64_t strtab_off = 0;
    if (nrp == 0 || strsz == 0 || strsz > 16 * 1024 * 1024 ||
        !vaddr_to_off(segs, nsegs, strtab_vaddr, &strtab_off) ||
        strtab_off + strsz > fsz) {
        close(fd);
        return false;
    }

    /* Collect in-place patches to apply */
    uint64_t patch_file_off[8];
    char patch_bytes[8][512];
    size_t patch_len[8];
    int npatch = 0;

    for (int i = 0; i < nrp; i++) {
        uint64_t ro = rp_offs[i];
        if (ro >= strsz) continue;
        size_t max_read = (size_t)((strsz - ro) < 511 ? (strsz - ro) : 511);
        char old_val[512];
        if (pread(fd, old_val, max_read, (off_t)(strtab_off + ro)) != (ssize_t)max_read) continue;
        old_val[max_read] = '\0';
        size_t old_len = strlen(old_val);
        if (old_len == 0 || strstr(old_val, OLD_PREFIX "/lib") == NULL) continue;

        /* Skip if another DT_NEEDED/DT_SONAME suffix-merges strictly inside this slot */
        bool aliased = false;
        for (int k = 0; k < nother; k++) {
            if (other_offs[k] > ro && other_offs[k] <= ro + old_len) {
                aliased = true;
                break;
            }
        }
        if (aliased) continue;

        char new_val[512];
        if (!rewrite_runpath_value(old_val, old_len, origin_rep, new_val, sizeof(new_val))) continue;
        memset(patch_bytes[npatch], 0, old_len);
        memcpy(patch_bytes[npatch], new_val, strlen(new_val));
        patch_file_off[npatch] = strtab_off + ro;
        patch_len[npatch] = old_len;
        npatch++;
    }
    close(fd);
    if (npatch == 0) return false;

    if (!is_hardlinked) {
        int wfd = open(path, O_RDWR);
        if (wfd >= 0) {
            bool ok = true;
            for (int i = 0; i < npatch; i++) {
                if (pwrite(wfd, patch_bytes[i], patch_len[i], (off_t)patch_file_off[i]) != (ssize_t)patch_len[i]) {
                    ok = false;
                    break;
                }
            }
            close(wfd);
            return ok;
        }
        if (errno != ETXTBSY) return false;
    }

    /* Executable currently running (e.g. bash) or hardlinked: copy, patch, chmod, and atomic rename. */
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s.ghostty-rp.%d", path, (int)getpid());
    int in = open(path, O_RDONLY);
    if (in < 0) return false;
    int out = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, mode & 07777);
    if (out < 0) { close(in); return false; }
    char buf[16384];
    ssize_t r;
    bool ok = true;
    while ((r = read(in, buf, sizeof(buf))) > 0) {
        if (write(out, buf, (size_t)r) != r) { ok = false; break; }
    }
    close(in);
    if (r < 0) ok = false;
    if (ok) {
        for (int i = 0; i < npatch; i++) {
            if (pwrite(out, patch_bytes[i], patch_len[i], (off_t)patch_file_off[i]) != (ssize_t)patch_len[i]) {
                ok = false;
                break;
            }
        }
    }
    fchmod(out, mode & 07777);
    close(out);
    if (!ok || rename(tmp, path) != 0) {
        unlink(tmp);
        return false;
    }
    return true;
}

static int patch_runpath_tree(const char *root, const char *rel) {
    char dir_path[PATH_MAX];
    if (rel[0]) snprintf(dir_path, sizeof(dir_path), "%s/%s", root, rel);
    else snprintf(dir_path, sizeof(dir_path), "%s", root);
    DIR *d = opendir(dir_path);
    if (!d) return 0;
    int patched = 0;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        if (!strcmp(ent->d_name, ".") || !strcmp(ent->d_name, "..")) continue;
        char child_rel[PATH_MAX], full[PATH_MAX];
        if (rel[0]) snprintf(child_rel, sizeof(child_rel), "%s/%s", rel, ent->d_name);
        else snprintf(child_rel, sizeof(child_rel), "%s", ent->d_name);
        snprintf(full, sizeof(full), "%s/%s", root, child_rel);
        struct stat st;
        if (lstat(full, &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) {
            patched += patch_runpath_tree(root, child_rel);
        } else if (S_ISREG(st.st_mode)) {
            if (patch_elf_runpath(full, child_rel, st.st_mode)) patched++;
        }
    }
    closedir(d);
    return patched;
}

#define MAX_TEXT_RELOC_BYTES (32u * 1024u * 1024u)

static bool buf_has_old_ref(const char *data, size_t len) {
    const char *olds[3] = { OLD_PREFIX, OLD_HOME, OLD_CACHE };
    const char *news[3] = { g_prefix, g_home, g_cache };
    for (int k = 0; k < 3; k++) {
        size_t olen = strlen(olds[k]);
        size_t nlen = strlen(news[k]);
        size_t pos = 0;
        while (pos + olen <= len) {
            const char *m = memmem(data + pos, len - pos, olds[k], olen);
            if (!m) break;
            size_t off = (size_t)(m - data);
            /* Ignore matches that are already part of the relocated destination path
             * (e.g. test prefixes mounted under /data/data/com.termux/files/usr/tmp). */
            if (nlen >= olen && strncmp(news[k], olds[k], olen) == 0 &&
                off + nlen <= len && memcmp(m, news[k], nlen) == 0) {
                pos = off + nlen;
                continue;
            }
            return true;
        }
    }
    return false;
}

/* Copy regular file, rewriting com.termux paths in text/script files (never binaries). */
static bool copy_file_relocated(const char *src, const char *dst, mode_t mode) {
    struct stat st;
    if (stat(src, &st) != 0) return false;

    int in = open(src, O_RDONLY);
    if (in < 0) return false;

    char parent[PATH_MAX];
    snprintf(parent, sizeof(parent), "%s", dst);
    char *slash = strrchr(parent, '/');
    if (slash && slash != parent) {
        *slash = '\0';
        mkdirs(parent, 0755);
    }

    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s.ghostty-tmp.%d", dst, (int)getpid());
    int out = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, mode & 07777);
    if (out < 0) {
        close(in);
        return false;
    }

    /* Probe first chunk to detect binary (ELF / NUL byte) vs text/script */
    char buf[16384];
    ssize_t first = read(in, buf, sizeof(buf));
    if (first < 0) {
        close(in);
        close(out);
        unlink(tmp);
        return false;
    }

    bool is_binary = false;
    size_t probe = (size_t)first < 8192 ? (size_t)first : 8192;
    if (probe >= 4 && memcmp(buf, "\x7f""ELF", 4) == 0) {
        is_binary = true;
    } else if (memchr(buf, '\0', probe) != NULL) {
        is_binary = true;
    }

    /* For NUL-free text/script files <= 32 MiB (e.g. large JS bundles like opencode),
     * rewrite all com.termux path references in body + shebang. Checking the full buffer
     * for NUL bytes ensures binary assets with ASCII headers are never corrupted. */
    if (!is_binary && st.st_size > 0 && (uint64_t)st.st_size <= MAX_TEXT_RELOC_BYTES) {
        size_t fsz = (size_t)st.st_size;
        char *all = malloc(fsz);
        if (all) {
            memcpy(all, buf, (size_t)first);
            size_t total = (size_t)first;
            ssize_t r = 0;
            while (total < fsz && (r = read(in, all + total, fsz - total)) > 0) {
                total += (size_t)r;
            }
            bool ok = false;
            if (r >= 0) {
                if (memchr(all, '\0', total) == NULL) {
                    ok = write_text_relocated(out, all, total);
                } else {
                    ok = (write(out, all, total) == (ssize_t)total);
                }
            }
            free(all);
            close(in);
            fchmod(out, mode & 07777);
            close(out);
            if (!ok || rename(tmp, dst) != 0) {
                unlink(tmp);
                return false;
            }
            return true;
        }
    }

    /* Binary file (or huge file / malloc fallback): stream untouched */
    if (first > 0) {
        if (write(out, buf, (size_t)first) != first) {
            close(in); close(out); unlink(tmp); return false;
        }
    }

    ssize_t r;
    while ((r = read(in, buf, sizeof(buf))) > 0) {
        if (write(out, buf, (size_t)r) != r) {
            close(in); close(out); unlink(tmp); return false;
        }
    }

    close(in);
    fchmod(out, mode & 07777);
    close(out);

    if (r < 0 || rename(tmp, dst) != 0) {
        unlink(tmp);
        return false;
    }
    return true;
}

static bool extract_tar(const char *archive, const char *dest_dir) {
    if (!mkdirs(dest_dir, 0755)) return false;
    const char *flag = NULL;
    size_t len = strlen(archive);
    if (len > 3 && strcmp(archive + len - 3, ".xz") == 0) flag = "-J";
    else if (len > 3 && strcmp(archive + len - 3, ".gz") == 0) flag = "-z";
    else if (len > 4 && strcmp(archive + len - 4, ".zst") == 0) flag = "--zstd";
    else if (len > 4 && strcmp(archive + len - 4, ".bz2") == 0) flag = "-j";

    char tar_bin[PATH_MAX];
    snprintf(tar_bin, sizeof(tar_bin), "%s/bin/tar", g_prefix);
    if (access(tar_bin, X_OK) != 0) {
        snprintf(tar_bin, sizeof(tar_bin), "tar");
    }

    pid_t pid = fork();
    if (pid < 0) return false;
    if (pid == 0) {
        const char *old_path = getenv("PATH");
        char path_env[PATH_MAX * 2];
        snprintf(path_env, sizeof(path_env), "%s/bin:%s", g_prefix, old_path && old_path[0] ? old_path : "/system/bin");
        setenv("PATH", path_env, 1);
        char lib_env[PATH_MAX];
        snprintf(lib_env, sizeof(lib_env), "%s/lib", g_prefix);
        setenv("LD_LIBRARY_PATH", lib_env, 1);

        if (flag) {
            execlp(tar_bin, tar_bin, flag, "-xf", archive, "-C", dest_dir, "--no-same-owner", NULL);
        } else {
            execlp(tar_bin, tar_bin, "-xf", archive, "-C", dest_dir, "--no-same-owner", NULL);
        }
        _exit(127);
    }
    int status = 0;
    if (waitpid(pid, &status, 0) < 0) return false;
    return WIFEXITED(status) && WEXITSTATUS(status) == 0;
}

static bool extract_ar(const char *deb_path, const char *out_dir,
                       char *control_out, size_t control_sz,
                       char *data_out, size_t data_sz) {
    control_out[0] = '\0';
    data_out[0] = '\0';
    int fd = open(deb_path, O_RDONLY);
    if (fd < 0) {
        fprintf(stderr, "dpkg-ghostty: cannot open '%s': %s\n", deb_path, strerror(errno));
        return false;
    }

    char magic[8];
    if (read(fd, magic, 8) != 8 || memcmp(magic, "!<arch>\n", 8) != 0) {
        fprintf(stderr, "dpkg-ghostty: '%s' is not a valid ar/deb archive\n", deb_path);
        close(fd);
        return false;
    }

    char hdr[60];
    while (read(fd, hdr, 60) == 60) {
        if (hdr[58] != '`' || hdr[59] != '\n') break;
        char name[17];
        memcpy(name, hdr, 16);
        name[16] = '\0';
        for (int i = 15; i >= 0 && (name[i] == ' ' || name[i] == '/'); i--) name[i] = '\0';

        char size_str[11];
        memcpy(size_str, hdr + 48, 10);
        size_str[10] = '\0';
        off_t msize = strtoll(size_str, NULL, 10);
        if (msize < 0) break;

        bool is_control = strncmp(name, "control.tar", 11) == 0;
        bool is_data    = strncmp(name, "data.tar", 8) == 0;

        if (is_control || is_data) {
            char dest[PATH_MAX];
            snprintf(dest, sizeof(dest), "%s/%s", out_dir, name);
            int out = open(dest, O_WRONLY | O_CREAT | O_TRUNC, 0600);
            if (out < 0) { close(fd); return false; }
            off_t left = msize;
            char buf[16384];
            while (left > 0) {
                size_t want = left > (off_t)sizeof(buf) ? sizeof(buf) : (size_t)left;
                ssize_t r = read(fd, buf, want);
                if (r <= 0 || write(out, buf, (size_t)r) != r) {
                    close(out); close(fd); return false;
                }
                left -= r;
            }
            close(out);
            if (is_control) snprintf(control_out, control_sz, "%s", dest);
            if (is_data)    snprintf(data_out, data_sz, "%s", dest);
        } else {
            if (lseek(fd, msize, SEEK_CUR) < 0) break;
        }
        if (msize & 1) {
            char pad;
            if (read(fd, &pad, 1) != 1) break;
        }
    }
    close(fd);
    return control_out[0] != '\0' && data_out[0] != '\0';
}

static bool relocate_tree(const char *src_root, const char *rel, FILE *list_fp) {
    char src_dir[PATH_MAX];
    if (rel[0]) snprintf(src_dir, sizeof(src_dir), "%s/%s", src_root, rel);
    else snprintf(src_dir, sizeof(src_dir), "%s", src_root);

    DIR *d = opendir(src_dir);
    if (!d) return false;

    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        if (!strcmp(ent->d_name, ".") || !strcmp(ent->d_name, "..")) continue;
        char child_rel[PATH_MAX];
        if (rel[0]) snprintf(child_rel, sizeof(child_rel), "%s/%s", rel, ent->d_name);
        else snprintf(child_rel, sizeof(child_rel), "%s", ent->d_name);

        char src_path[PATH_MAX], dst_path[PATH_MAX];
        snprintf(src_path, sizeof(src_path), "%s/%s", src_root, child_rel);
        snprintf(dst_path, sizeof(dst_path), "%s/%s", g_prefix, child_rel);

        struct stat st;
        if (lstat(src_path, &st) != 0) continue;

        if (S_ISDIR(st.st_mode)) {
            mkdirs(dst_path, (st.st_mode & 07777) | 0700);
            if (list_fp) fprintf(list_fp, "%s\n", dst_path);
            relocate_tree(src_root, child_rel, list_fp);
        } else if (S_ISLNK(st.st_mode)) {
            char target[PATH_MAX];
            ssize_t tl = readlink(src_path, target, sizeof(target) - 1);
            if (tl >= 0) {
                target[tl] = '\0';
                char new_target[PATH_MAX];
                replace_prefix(target, new_target, sizeof(new_target));
                char parent[PATH_MAX];
                snprintf(parent, sizeof(parent), "%s", dst_path);
                char *slash = strrchr(parent, '/');
                if (slash && slash != parent) { *slash = '\0'; mkdirs(parent, 0755); }
                unlink(dst_path);
                if (symlink(new_target, dst_path) == 0 && list_fp) {
                    fprintf(list_fp, "%s\n", dst_path);
                }
            }
        } else if (S_ISREG(st.st_mode)) {
            if (copy_file_relocated(src_path, dst_path, st.st_mode)) {
                patch_elf_runpath(dst_path, child_rel, st.st_mode);
                if (list_fp) fprintf(list_fp, "%s\n", dst_path);
            }
        }
    }
    closedir(d);
    return true;
}

static void extract_field(const char *stanza, const char *key, char *out, size_t out_sz) {
    out[0] = '\0';
    size_t klen = strlen(key);
    const char *p = stanza;
    while (*p) {
        const char *eol = strchr(p, '\n');
        size_t llen = eol ? (size_t)(eol - p) : strlen(p);
        if (llen > klen + 1 && strncmp(p, key, klen) == 0 && p[klen] == ':') {
            const char *v = p + klen + 1;
            while (v < p + llen && (*v == ' ' || *v == '\t')) v++;
            size_t vlen = (size_t)((p + llen) - v);
            if (vlen >= out_sz) vlen = out_sz - 1;
            memcpy(out, v, vlen);
            out[vlen] = '\0';
            return;
        }
        if (!eol) break;
        p = eol + 1;
    }
}

static char *read_file_all(const char *path) {
    FILE *fp = fopen(path, "rb");
    if (!fp) return NULL;
    fseek(fp, 0, SEEK_END);
    long sz = ftell(fp);
    if (sz < 0) { fclose(fp); return NULL; }
    fseek(fp, 0, SEEK_SET);
    char *buf = malloc((size_t)sz + 1);
    if (!buf) { fclose(fp); return NULL; }
    size_t rd = fread(buf, 1, (size_t)sz, fp);
    buf[rd] = '\0';
    fclose(fp);
    return buf;
}

/* Replace or append a package stanza in <admindir>/status */
static bool update_status_file(const char *pkg, const char *new_stanza) {
    char status_path[PATH_MAX], tmp_path[PATH_MAX];
    snprintf(status_path, sizeof(status_path), "%s/status", g_admindir);
    snprintf(tmp_path, sizeof(tmp_path), "%s/status.ghostty-tmp", g_admindir);

    char *old = read_file_all(status_path);
    FILE *out = fopen(tmp_path, "wb");
    if (!out) { free(old); return false; }

    bool replaced = false;
    if (old) {
        char *p = old;
        while (*p) {
            while (*p == '\n') p++;
            if (!*p) break;
            char *end = strstr(p, "\n\n");
            size_t len = end ? (size_t)(end - p) : strlen(p);
            char saved = p[len];
            p[len] = '\0';

            char spkg[256];
            extract_field(p, "Package", spkg, sizeof(spkg));
            if (strcmp(spkg, pkg) == 0) {
                if (new_stanza && !replaced) {
                    fprintf(out, "%s\n\n", new_stanza);
                    replaced = true;
                }
            } else {
                fprintf(out, "%s\n\n", p);
            }

            p[len] = saved;
            if (!end) break;
            p = end + 2;
        }
        free(old);
    }

    if (new_stanza && !replaced) {
        fprintf(out, "%s\n\n", new_stanza);
    }
    fclose(out);
    return rename(tmp_path, status_path) == 0;
}

/* Build a stanza with Status line rewritten to new_status */
static char *set_stanza_status(const char *control, const char *new_status) {
    size_t cap = strlen(control) + strlen(new_status) + 64;
    char *out = malloc(cap);
    if (!out) return NULL;
    out[0] = '\0';
    bool wrote_status = false;

    const char *p = control;
    while (*p) {
        const char *eol = strchr(p, '\n');
        size_t llen = eol ? (size_t)(eol - p) : strlen(p);
        if (llen > 0) {
            if (llen >= 7 && strncmp(p, "Status:", 7) == 0) {
                strcat(out, "Status: ");
                strcat(out, new_status);
                strcat(out, "\n");
                wrote_status = true;
            } else {
                size_t cur = strlen(out);
                memcpy(out + cur, p, llen);
                out[cur + llen] = '\n';
                out[cur + llen + 1] = '\0';
            }
        }
        if (!eol) break;
        p = eol + 1;
        if (!wrote_status && strncmp(p, "Priority:", 9) == 0) {
            strcat(out, "Status: ");
            strcat(out, new_status);
            strcat(out, "\n");
            wrote_status = true;
        }
    }
    if (!wrote_status) {
        strcat(out, "Status: ");
        strcat(out, new_status);
        strcat(out, "\n");
    }
    size_t olen = strlen(out);
    while (olen > 0 && out[olen - 1] == '\n') out[--olen] = '\0';
    return out;
}

static int unpack_one_deb(const char *deb_path, const char *info_dir) {
    char tmpl[PATH_MAX];
    snprintf(tmpl, sizeof(tmpl), "%s/tmp/dpkg-ghostty.XXXXXX", g_prefix);
    mkdirs(g_prefix, 0755);
    char tmp_parent[PATH_MAX];
    snprintf(tmp_parent, sizeof(tmp_parent), "%s/tmp", g_prefix);
    mkdirs(tmp_parent, 0700);
    if (!mkdtemp(tmpl)) {
        fprintf(stderr, "dpkg-ghostty: mkdtemp failed: %s\n", strerror(errno));
        return 2;
    }

    char ctrl_arc[PATH_MAX], data_arc[PATH_MAX];
    char ctrl_dir[PATH_MAX], data_dir[PATH_MAX];
    snprintf(ctrl_dir, sizeof(ctrl_dir), "%s/ctrl", tmpl);
    snprintf(data_dir, sizeof(data_dir), "%s/data", tmpl);

    if (!extract_ar(deb_path, tmpl, ctrl_arc, sizeof(ctrl_arc), data_arc, sizeof(data_arc)) ||
        !extract_tar(ctrl_arc, ctrl_dir) ||
        !extract_tar(data_arc, data_dir)) {
        fprintf(stderr, "dpkg-ghostty: failed extracting '%s'\n", deb_path);
        rm_rf(tmpl);
        return 2;
    }

    char ctrl_path[PATH_MAX];
    snprintf(ctrl_path, sizeof(ctrl_path), "%s/control", ctrl_dir);
    char *ctrl_text = read_file_all(ctrl_path);
    if (!ctrl_text) {
        fprintf(stderr, "dpkg-ghostty: missing control file in '%s'\n", deb_path);
        rm_rf(tmpl);
        return 2;
    }

    char pkg[256], ver[256];
    extract_field(ctrl_text, "Package", pkg, sizeof(pkg));
    extract_field(ctrl_text, "Version", ver, sizeof(ver));
    printf("Unpacking %s (%s) ...\n", pkg, ver);
    status_printf("processing: upgrade: %s\n", pkg);
    status_printf("status: %s: half-installed\n", pkg);
    status_printf("status: %s: unpacked\n", pkg);

    char list_path[PATH_MAX];
    snprintf(list_path, sizeof(list_path), "%s/%s.list", info_dir, pkg);
    FILE *list_fp = fopen(list_path, "wb");

    char relocated_src[PATH_MAX];
    snprintf(relocated_src, sizeof(relocated_src), "%s%s", data_dir, OLD_PREFIX);
    if (access(relocated_src, F_OK) == 0) {
        relocate_tree(relocated_src, "", list_fp);
    } else {
        /* Fallback: extract straight from data_dir if package has no com.termux prefix */
        relocate_tree(data_dir, "", list_fp);
    }
    if (list_fp) fclose(list_fp);

    char *new_stanza = set_stanza_status(ctrl_text, "install ok unpacked");
    if (new_stanza) {
        update_status_file(pkg, new_stanza);
        free(new_stanza);
    }
    free(ctrl_text);
    rm_rf(tmpl);
    return 0;
}

static bool relocate_text_file_in_place(const char *path, mode_t mode, uint64_t fsz) {
    if (fsz == 0 || fsz > MAX_TEXT_RELOC_BYTES) return false;
    int in = open(path, O_RDONLY);
    if (in < 0) return false;

    unsigned char hdr[8192];
    ssize_t first = read(in, hdr, sizeof(hdr));
    if (first <= 0) { close(in); return false; }
    if (((size_t)first >= 4 && memcmp(hdr, "\x7f""ELF", 4) == 0) ||
        memchr(hdr, '\0', (size_t)first) != NULL) {
        close(in);
        return false;
    }

    char *all = malloc((size_t)fsz);
    if (!all) { close(in); return false; }
    memcpy(all, hdr, (size_t)first);
    size_t total = (size_t)first;
    ssize_t r = 0;
    while (total < (size_t)fsz && (r = read(in, all + total, (size_t)fsz - total)) > 0) {
        total += (size_t)r;
    }
    close(in);
    if (r < 0 || memchr(all, '\0', total) != NULL || !buf_has_old_ref(all, total)) {
        free(all);
        return false;
    }

    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s.ghostty-tr.%d", path, (int)getpid());
    int out = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, mode & 07777);
    if (out < 0) { free(all); return false; }
    bool ok = write_text_relocated(out, all, total);
    free(all);
    fchmod(out, mode & 07777);
    close(out);
    if (!ok || rename(tmp, path) != 0) {
        unlink(tmp);
        return false;
    }
    return true;
}

static int relocate_text_tree(const char *root, const char *rel) {
    char dir_path[PATH_MAX];
    if (rel[0]) snprintf(dir_path, sizeof(dir_path), "%s/%s", root, rel);
    else snprintf(dir_path, sizeof(dir_path), "%s", root);
    DIR *d = opendir(dir_path);
    if (!d) return 0;
    int relocated = 0;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        if (!strcmp(ent->d_name, ".") || !strcmp(ent->d_name, "..")) continue;
        char child_rel[PATH_MAX], full[PATH_MAX];
        if (rel[0]) snprintf(child_rel, sizeof(child_rel), "%s/%s", rel, ent->d_name);
        else snprintf(child_rel, sizeof(child_rel), "%s", ent->d_name);
        snprintf(full, sizeof(full), "%s/%s", root, child_rel);
        struct stat st;
        if (lstat(full, &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) {
            relocated += relocate_text_tree(root, child_rel);
        } else if (S_ISREG(st.st_mode)) {
            if (relocate_text_file_in_place(full, st.st_mode, (uint64_t)st.st_size)) {
                relocated++;
            }
        }
    }
    closedir(d);
    return relocated;
}

static int cmd_unpack(int count, char **debs) {
    char info_dir[PATH_MAX];
    snprintf(info_dir, sizeof(info_dir), "%s/info", g_admindir);
    mkdirs(info_dir, 0755);

    int rc = 0;
    for (int i = 0; i < count; i++) {
        struct stat st;
        if (stat(debs[i], &st) == 0 && S_ISDIR(st.st_mode)) {
            /* apt passes --unpack -R <tmp-dir> containing symlinks to *.deb files */
            DIR *d = opendir(debs[i]);
            if (!d) continue;
            struct dirent *ent;
            while ((ent = readdir(d)) != NULL) {
                size_t nl = strlen(ent->d_name);
                if (nl > 4 && strcmp(ent->d_name + nl - 4, ".deb") == 0) {
                    char child[PATH_MAX];
                    snprintf(child, sizeof(child), "%s/%s", debs[i], ent->d_name);
                    if (unpack_one_deb(child, info_dir) != 0) rc = 2;
                }
            }
            closedir(d);
            continue;
        }
        if (unpack_one_deb(debs[i], info_dir) != 0) rc = 2;
    }
    return rc;
}

static int cmd_configure(int count, char **pkgs, bool all) {
    char status_path[PATH_MAX];
    snprintf(status_path, sizeof(status_path), "%s/status", g_admindir);
    char *all_text = read_file_all(status_path);
    if (!all_text) return 0;

    char *p = all_text;
    while (*p) {
        while (*p == '\n') p++;
        if (!*p) break;
        char *end = strstr(p, "\n\n");
        size_t len = end ? (size_t)(end - p) : strlen(p);
        char saved = p[len];
        p[len] = '\0';

        char pkg[256], ver[256], status[256];
        extract_field(p, "Package", pkg, sizeof(pkg));
        extract_field(p, "Version", ver, sizeof(ver));
        extract_field(p, "Status", status, sizeof(status));

        bool match = false;
        if (all) {
            match = strstr(status, "unpacked") != NULL || strstr(status, "half-configured") != NULL;
        } else {
            for (int i = 0; i < count; i++) {
                if (strcmp(pkgs[i], pkg) == 0) { match = true; break; }
            }
        }
        if (match && pkg[0]) {
            printf("Setting up %s (%s) ...\n", pkg, ver);
            status_printf("processing: configure: %s\n", pkg);
            status_printf("status: %s: half-configured\n", pkg);
            char *updated = set_stanza_status(p, "install ok installed");
            if (updated) {
                update_status_file(pkg, updated);
                free(updated);
            }
            status_printf("status: %s: installed\n", pkg);
        }

        p[len] = saved;
        if (!end) break;
        p = end + 2;
    }
    free(all_text);
    return 0;
}

static int cmd_remove(int count, char **pkgs) {
    char info_dir[PATH_MAX];
    snprintf(info_dir, sizeof(info_dir), "%s/info", g_admindir);
    for (int i = 0; i < count; i++) {
        char pkg[256];
        snprintf(pkg, sizeof(pkg), "%s", pkgs[i]);
        char *colon = strchr(pkg, ':');
        if (colon) *colon = '\0';

        printf("Removing %s ...\n", pkgs[i]);
        status_printf("processing: remove: %s\n", pkg);
        status_printf("status: %s: half-configured\n", pkg);
        status_printf("status: %s: half-installed\n", pkg);
        char list_path[PATH_MAX];
        snprintf(list_path, sizeof(list_path), "%s/%s.list", info_dir, pkg);
        FILE *fp = fopen(list_path, "rb");
        if (fp) {
            char line[PATH_MAX];
            while (fgets(line, sizeof(line), fp)) {
                size_t l = strlen(line);
                while (l > 0 && (line[l - 1] == '\n' || line[l - 1] == '\r')) line[--l] = '\0';
                if (l == 0) continue;
                struct stat st;
                if (lstat(line, &st) == 0 && !S_ISDIR(st.st_mode)) {
                    unlink(line);
                }
            }
            fclose(fp);
            unlink(list_path);
        }
        update_status_file(pkg, NULL);
        status_printf("status: %s: not-installed\n", pkg);
    }
    return 0;
}

int main(int argc, char **argv) {
    const char *env_prefix = getenv("PREFIX");
    snprintf(g_prefix, sizeof(g_prefix), "%s", env_prefix && env_prefix[0] ? env_prefix : OLD_PREFIX);
    const char *env_home = getenv("HOME");
    snprintf(g_home, sizeof(g_home), "%s", env_home && env_home[0] ? env_home : OLD_HOME);
    snprintf(g_cache, sizeof(g_cache), "%s", OLD_CACHE);
    snprintf(g_admindir, sizeof(g_admindir), "%s/var/lib/dpkg", g_prefix);

    /* Derive cache dir from prefix suffix (<app>/files/usr -> <app>/cache) */
    size_t plen = strlen(g_prefix);
    while (plen > 1 && g_prefix[plen - 1] == '/') g_prefix[--plen] = '\0';
    const char *suffix = "/files/usr";
    size_t slen = strlen(suffix);
    if (plen > slen && strcmp(g_prefix + plen - slen, suffix) == 0) {
        size_t base_len = plen - slen;
        if (base_len + 7 < sizeof(g_cache)) {
            memcpy(g_cache, g_prefix, base_len);
            strcpy(g_cache + base_len, "/cache");
        }
    }

    enum { CMD_NONE, CMD_UNPACK, CMD_CONFIGURE, CMD_REMOVE, CMD_SET_SELECTIONS, CMD_GET_SELECTIONS, CMD_PATCH_RUNPATH, CMD_RELOCATE_TEXT } cmd = CMD_NONE;
    bool pending = false;
    char **items = calloc((size_t)argc + 1, sizeof(char *));
    int nitems = 0;

    for (int i = 1; i < argc; i++) {
        const char *a = argv[i];
        if (strcmp(a, "--version") == 0) {
            printf("Debian 'dpkg' package management program version 1.22.0 (%s).\n", ARCH_NAME);
            free(items);
            return 0;
        } else if (strcmp(a, "--print-architecture") == 0) {
            printf("%s\n", ARCH_NAME);
            free(items);
            return 0;
        } else if (strcmp(a, "--set-selections") == 0) {
            cmd = CMD_SET_SELECTIONS;
        } else if (strcmp(a, "--get-selections") == 0) {
            cmd = CMD_GET_SELECTIONS;
        } else if (strcmp(a, "--patch-runpath") == 0) {
            cmd = CMD_PATCH_RUNPATH;
        } else if (strcmp(a, "--relocate-text") == 0) {
            cmd = CMD_RELOCATE_TEXT;
        } else if (strcmp(a, "--status-fd") == 0 && i + 1 < argc) {
            g_status_fd = atoi(argv[++i]);
        } else if (strncmp(a, "--status-fd=", 12) == 0) {
            g_status_fd = atoi(a + 12);
        } else if (strncmp(a, "--admindir=", 11) == 0) {
            snprintf(g_admindir, sizeof(g_admindir), "%s", a + 11);
        } else if (strcmp(a, "--unpack") == 0 || strcmp(a, "-i") == 0 || strcmp(a, "--install") == 0) {
            cmd = CMD_UNPACK;
        } else if (strcmp(a, "--configure") == 0) {
            cmd = CMD_CONFIGURE;
        } else if (strcmp(a, "--remove") == 0 || strcmp(a, "--purge") == 0 || strcmp(a, "-r") == 0 || strcmp(a, "-P") == 0) {
            cmd = CMD_REMOVE;
        } else if (strcmp(a, "-a") == 0 || strcmp(a, "--pending") == 0) {
            pending = true;
        } else if (a[0] == '-') {
            /* Ignore apt/dpkg options we don't need (--no-triggers, --force-*, --root=*, etc.) */
            continue;
        } else {
            items[nitems++] = argv[i];
        }
    }

    int rc = 0;
    if (cmd == CMD_UNPACK) {
        rc = cmd_unpack(nitems, items);
    } else if (cmd == CMD_CONFIGURE) {
        rc = cmd_configure(nitems, items, pending || nitems == 0);
    } else if (cmd == CMD_REMOVE) {
        rc = cmd_remove(nitems, items);
    } else if (cmd == CMD_SET_SELECTIONS) {
        char buf[4096];
        while (fgets(buf, sizeof(buf), stdin) != NULL) {
            /* Consume apt's selection state stream cleanly */
        }
        rc = 0;
    } else if (cmd == CMD_GET_SELECTIONS) {
        char status_path[PATH_MAX];
        snprintf(status_path, sizeof(status_path), "%s/status", g_admindir);
        char *all_text = read_file_all(status_path);
        if (all_text) {
            char *p = all_text;
            while (*p) {
                while (*p == '\n') p++;
                if (!*p) break;
                char *end = strstr(p, "\n\n");
                size_t len = end ? (size_t)(end - p) : strlen(p);
                char saved = p[len];
                p[len] = '\0';
                char pkg[256], status[256];
                extract_field(p, "Package", pkg, sizeof(pkg));
                extract_field(p, "Status", status, sizeof(status));
                if (pkg[0] && strstr(status, "installed")) {
                    printf("%s\t\t\t\t\tinstall\n", pkg);
                }
                p[len] = saved;
                if (!end) break;
                p = end + 2;
            }
            free(all_text);
        }
        rc = 0;
    } else if (cmd == CMD_PATCH_RUNPATH) {
        const char *root = (nitems > 0 && items[0][0]) ? items[0] : g_prefix;
        const char *subdirs[] = { "bin", "lib", "libexec", "sbin", NULL };
        int total = 0;
        for (int i = 0; subdirs[i] != NULL; i++) {
            total += patch_runpath_tree(root, subdirs[i]);
        }
        printf("Patched %d ELF RUNPATH entries in %s\n", total, root);
        rc = 0;
    } else if (cmd == CMD_RELOCATE_TEXT) {
        const char *root = (nitems > 0 && items[0][0]) ? items[0] : g_prefix;
        if (strcmp(g_prefix, OLD_PREFIX) == 0 && strcmp(g_home, OLD_HOME) == 0 && strcmp(g_cache, OLD_CACHE) == 0) {
            printf("Relocated 0 text files in %s\n", root);
        } else {
            const char *subdirs[] = { "bin", "lib", "libexec", "share", "etc", NULL };
            int total = 0;
            for (int i = 0; subdirs[i] != NULL; i++) {
                total += relocate_text_tree(root, subdirs[i]);
            }
            printf("Relocated %d text files in %s\n", total, root);
        }
        rc = 0;
    }
    free(items);
    return rc;
}
