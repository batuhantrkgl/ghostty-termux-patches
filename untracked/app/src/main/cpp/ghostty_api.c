/*
 * ghostty_api.c - Minimal native AF_UNIX IPC client for Ghostty's built-in Termux:API server.
 *
 * Packaged as jniLibs/<abi>/libghostty-api.so (16 KB aligned PIE executable) and invoked by
 * thin $PREFIX/bin/termux-* wrappers so clipboard/toast/notification/battery/volume/etc.
 * work in <2 ms without a separate Termux:API APK or sharedUserId mismatch.
 *
 * Connects to abstract Unix domain socket $GHOSTTY_API_SOCK (default:
 * "com.batuhantrkgl.ghostty.api") or, if the value starts with '/', a filesystem socket.
 *
 * Wire protocol (big-endian):
 *   Request:  u32 argc, [u32 arg_len, bytes] * argc, u32 stdin_len, stdin_bytes
 *   Response: u8 exit_code, u32 stdout_len, stdout_bytes, u32 stderr_len, stderr_bytes
 */

#include <errno.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define DEFAULT_SOCK_NAME "com.batuhantrkgl.ghostty.api"
#define MAX_STDIN_BYTES   (4U * 1024U * 1024U)
#define MAX_RESP_BYTES    (8U * 1024U * 1024U)

static int write_all(int fd, const void *buf, size_t len) {
    const uint8_t *p = (const uint8_t *)buf;
    size_t off = 0;
    while (off < len) {
        ssize_t n = write(fd, p + off, len - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        off += (size_t)n;
    }
    return 0;
}

static int read_all(int fd, void *buf, size_t len) {
    uint8_t *p = (uint8_t *)buf;
    size_t off = 0;
    while (off < len) {
        ssize_t n = read(fd, p + off, len - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        off += (size_t)n;
    }
    return 0;
}

static void put_be32(uint8_t out[4], uint32_t v) {
    out[0] = (uint8_t)((v >> 24) & 0xffu);
    out[1] = (uint8_t)((v >> 16) & 0xffu);
    out[2] = (uint8_t)((v >> 8) & 0xffu);
    out[3] = (uint8_t)(v & 0xffu);
}

static uint32_t get_be32(const uint8_t in[4]) {
    return ((uint32_t)in[0] << 24) |
           ((uint32_t)in[1] << 16) |
           ((uint32_t)in[2] << 8)  |
           (uint32_t)in[3];
}

static int write_be32(int fd, uint32_t v) {
    uint8_t b[4];
    put_be32(b, v);
    return write_all(fd, b, 4);
}

static int read_be32(int fd, uint32_t *out) {
    uint8_t b[4];
    if (read_all(fd, b, 4) != 0) return -1;
    *out = get_be32(b);
    return 0;
}

static int should_read_stdin(int argc, char **argv) {
    if (argc < 2) return 0;
    const char *cmd = argv[1];
    if (strcmp(cmd, "clipboard-set") == 0) {
        return argc == 2;
    }
    if (strcmp(cmd, "toast") == 0) {
        if (isatty(STDIN_FILENO)) return 0;
        for (int i = 2; i < argc; i++) {
            if (strcmp(argv[i], "-g") == 0 && i + 1 < argc) { i++; continue; }
            if (argv[i][0] == '-' && argv[i][1] != '\0') continue;
            return 0; /* positional text provided */
        }
        return 1;
    }
    if (strcmp(cmd, "notification") == 0) {
        if (isatty(STDIN_FILENO)) return 0;
        for (int i = 2; i < argc; i++) {
            if (strcmp(argv[i], "-c") == 0 || strcmp(argv[i], "--content") == 0) return 0;
        }
        return 1;
    }
    if (strcmp(cmd, "share") == 0) {
        if (isatty(STDIN_FILENO)) return 0;
        for (int i = 2; i < argc; i++) {
            if ((strcmp(argv[i], "-a") == 0 || strcmp(argv[i], "--action") == 0 ||
                 strcmp(argv[i], "-c") == 0 || strcmp(argv[i], "--content-type") == 0 ||
                 strcmp(argv[i], "-t") == 0 || strcmp(argv[i], "--title") == 0) &&
                i + 1 < argc) {
                i++;
                continue;
            }
            if (argv[i][0] == '-' && argv[i][1] != '\0') continue;
            return 0; /* file arg provided */
        }
        return 1;
    }
    return 0;
}

static uint8_t *read_stdin_all(uint32_t *len_out) {
    size_t cap = 4096;
    size_t len = 0;
    uint8_t *buf = (uint8_t *)malloc(cap);
    if (!buf) return NULL;

    for (;;) {
        if (len == cap) {
            if (cap >= MAX_STDIN_BYTES) break;
            size_t ncap = cap * 2;
            if (ncap > MAX_STDIN_BYTES) ncap = MAX_STDIN_BYTES;
            uint8_t *nb = (uint8_t *)realloc(buf, ncap);
            if (!nb) { free(buf); return NULL; }
            buf = nb;
            cap = ncap;
        }
        ssize_t n = read(STDIN_FILENO, buf + len, cap - len);
        if (n < 0) {
            if (errno == EINTR) continue;
            free(buf);
            return NULL;
        }
        if (n == 0) break;
        len += (size_t)n;
    }
    *len_out = (uint32_t)len;
    return buf;
}

static int connect_api_socket(const char *sock_spec) {
    if (!sock_spec || !sock_spec[0]) sock_spec = DEFAULT_SOCK_NAME;

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;

    size_t nlen = strlen(sock_spec);
    socklen_t addrlen;
    if (sock_spec[0] == '/') {
        if (nlen >= sizeof(addr.sun_path)) {
            fprintf(stderr, "ghostty-api: socket path too long: %s\n", sock_spec);
            return -1;
        }
        memcpy(addr.sun_path, sock_spec, nlen + 1);
        addrlen = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + nlen + 1);
    } else {
        if (sock_spec[0] == '@') {
            sock_spec++;
            nlen--;
        }
        if (nlen == 0 || nlen + 1 > sizeof(addr.sun_path)) {
            fprintf(stderr, "ghostty-api: invalid abstract socket name\n");
            return -1;
        }
        addr.sun_path[0] = '\0';
        memcpy(addr.sun_path + 1, sock_spec, nlen);
        addrlen = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + nlen);
    }

    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) {
        fprintf(stderr, "ghostty-api: socket() failed: %s\n", strerror(errno));
        return -1;
    }
    if (connect(fd, (struct sockaddr *)&addr, addrlen) != 0) {
        fprintf(stderr, "ghostty-api: cannot connect to Ghostty API server (%s): %s\n",
                sock_spec, strerror(errno));
        close(fd);
        return -1;
    }
    return fd;
}

static int copy_stream_from_sock(int sock, int out_fd, uint32_t len) {
    if (len > MAX_RESP_BYTES) {
        fprintf(stderr, "ghostty-api: response too large (%u bytes)\n", len);
        return -1;
    }
    uint8_t buf[8192];
    uint32_t rem = len;
    while (rem > 0) {
        size_t chunk = rem < sizeof(buf) ? (size_t)rem : sizeof(buf);
        if (read_all(sock, buf, chunk) != 0) return -1;
        if (write_all(out_fd, buf, chunk) != 0) return -1;
        rem -= (uint32_t)chunk;
    }
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr,
                "usage: ghostty-api <command> [args...]\n"
                "commands: api-status, clipboard-get, clipboard-set, toast, vibrate,\n"
                "          notification, notification-remove, battery-status, volume,\n"
                "          brightness, open-url, share\n");
        return 2;
    }

    uint8_t *stdin_buf = NULL;
    uint32_t stdin_len = 0;
    if (should_read_stdin(argc, argv)) {
        stdin_buf = read_stdin_all(&stdin_len);
        if (!stdin_buf) {
            fprintf(stderr, "ghostty-api: failed reading stdin\n");
            return 1;
        }
    }

    const char *sock_spec = getenv("GHOSTTY_API_SOCK");
    int sock = connect_api_socket(sock_spec);
    if (sock < 0) {
        free(stdin_buf);
        return 1;
    }

    uint32_t send_argc = (uint32_t)(argc - 1);
    int rc = 1;
    if (write_be32(sock, send_argc) != 0) goto io_err;
    for (int i = 1; i < argc; i++) {
        uint32_t alen = (uint32_t)strlen(argv[i]);
        if (write_be32(sock, alen) != 0) goto io_err;
        if (alen > 0 && write_all(sock, argv[i], alen) != 0) goto io_err;
    }
    if (write_be32(sock, stdin_len) != 0) goto io_err;
    if (stdin_len > 0 && write_all(sock, stdin_buf, stdin_len) != 0) goto io_err;
    free(stdin_buf);
    stdin_buf = NULL;

    uint8_t exit_code = 1;
    uint32_t stdout_len = 0, stderr_len = 0;
    if (read_all(sock, &exit_code, 1) != 0) goto io_err;
    if (read_be32(sock, &stdout_len) != 0) goto io_err;
    if (copy_stream_from_sock(sock, STDOUT_FILENO, stdout_len) != 0) goto io_err;
    if (read_be32(sock, &stderr_len) != 0) goto io_err;
    if (copy_stream_from_sock(sock, STDERR_FILENO, stderr_len) != 0) goto io_err;

    rc = (int)exit_code;
    close(sock);
    return rc;

io_err:
    fprintf(stderr, "ghostty-api: IPC error: %s\n", strerror(errno));
    free(stdin_buf);
    close(sock);
    return 1;
}
