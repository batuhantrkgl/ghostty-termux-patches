package com.termux.app.ghostty;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure Java wire-protocol and argument-parsing helpers for Ghostty's built-in Termux:API IPC.
 * Kept free of Android framework dependencies so every path is unit-testable on the JVM.
 */
public final class GhosttyApiProtocol {

    public static final int MAX_ARGC = 256;
    public static final int MAX_ARG_BYTES = 1024 * 1024;
    public static final int MAX_STDIN_BYTES = 4 * 1024 * 1024;

    private GhosttyApiProtocol() {}

    public static final class Request {
        @NonNull public final List<String> args;
        @NonNull public final byte[] stdin;

        public Request(@NonNull List<String> args, @NonNull byte[] stdin) {
            this.args = args;
            this.stdin = stdin;
        }

        @NonNull
        public String command() {
            return args.isEmpty() ? "" : args.get(0);
        }

        @NonNull
        public String stdinUtf8() {
            return new String(stdin, StandardCharsets.UTF_8);
        }
    }

    public static final class Response {
        public final int exitCode;
        @NonNull public final byte[] stdout;
        @NonNull public final byte[] stderr;

        public Response(int exitCode, @NonNull byte[] stdout, @NonNull byte[] stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        @NonNull
        public static Response ok(@NonNull String stdout) {
            return new Response(0, stdout.getBytes(StandardCharsets.UTF_8), new byte[0]);
        }

        @NonNull
        public static Response ok() {
            return new Response(0, new byte[0], new byte[0]);
        }

        @NonNull
        public static Response error(int code, @NonNull String message) {
            String msg = message.endsWith("\n") ? message : (message + "\n");
            return new Response(code, new byte[0], msg.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static final class ToastOptions {
        public boolean shortDuration = false;
        @NonNull public String gravity = "bottom";
        @NonNull public String text = "";
    }

    public static final class VibrateOptions {
        public long durationMs = 1000L;
        public boolean force = false;
    }

    public static final class NotificationOptions {
        @NonNull public String title = "";
        @NonNull public String content = "";
        @NonNull public String id = "ghostty-api";
        @NonNull public String priority = "default";
        public boolean ongoing = false;
    }

    public static final class ShareOptions {
        @NonNull public String action = "send";
        @NonNull public String contentType = "text/plain";
        @NonNull public String title = "";
        @Nullable public String filePath = null;
        @NonNull public String text = "";
    }

    @NonNull
    public static Request readRequest(@NonNull InputStream rawIn) throws IOException {
        DataInputStream in = new DataInputStream(rawIn);
        int argc = in.readInt();
        if (argc < 0 || argc > MAX_ARGC) {
            throw new IOException("Invalid argc: " + argc);
        }
        List<String> args = new ArrayList<>(argc);
        for (int i = 0; i < argc; i++) {
            int alen = in.readInt();
            if (alen < 0 || alen > MAX_ARG_BYTES) {
                throw new IOException("Invalid arg length: " + alen);
            }
            args.add(new String(readExact(in, alen), StandardCharsets.UTF_8));
        }
        int slen = in.readInt();
        if (slen < 0 || slen > MAX_STDIN_BYTES) {
            throw new IOException("Invalid stdin length: " + slen);
        }
        byte[] stdin = readExact(in, slen);
        return new Request(args, stdin);
    }

    public static void writeRequest(@NonNull OutputStream rawOut, @NonNull Request req) throws IOException {
        DataOutputStream out = new DataOutputStream(rawOut);
        out.writeInt(req.args.size());
        for (String arg : req.args) {
            byte[] b = arg.getBytes(StandardCharsets.UTF_8);
            out.writeInt(b.length);
            if (b.length > 0) out.write(b);
        }
        out.writeInt(req.stdin.length);
        if (req.stdin.length > 0) out.write(req.stdin);
        out.flush();
    }

    public static void writeResponse(@NonNull OutputStream rawOut, @NonNull Response resp) throws IOException {
        DataOutputStream out = new DataOutputStream(rawOut);
        out.writeByte(resp.exitCode & 0xff);
        out.writeInt(resp.stdout.length);
        if (resp.stdout.length > 0) out.write(resp.stdout);
        out.writeInt(resp.stderr.length);
        if (resp.stderr.length > 0) out.write(resp.stderr);
        out.flush();
    }

    @NonNull
    public static Response readResponse(@NonNull InputStream rawIn) throws IOException {
        DataInputStream in = new DataInputStream(rawIn);
        int rc = in.readUnsignedByte();
        int outLen = in.readInt();
        byte[] stdout = readExact(in, outLen);
        int errLen = in.readInt();
        byte[] stderr = readExact(in, errLen);
        return new Response(rc, stdout, stderr);
    }

    @NonNull
    private static byte[] readExact(@NonNull DataInputStream in, int len) throws IOException {
        if (len == 0) return new byte[0];
        byte[] buf = new byte[len];
        in.readFully(buf);
        return buf;
    }

    @NonNull
    public static ToastOptions parseToast(@NonNull List<String> args, @NonNull String stdinText) {
        ToastOptions opts = new ToastOptions();
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < args.size(); i++) {
            String a = args.get(i);
            if ("-s".equals(a)) {
                opts.shortDuration = true;
            } else if ("-g".equals(a) && i + 1 < args.size()) {
                opts.gravity = args.get(++i);
            } else {
                if (sb.length() > 0) sb.append(' ');
                sb.append(a);
            }
        }
        opts.text = sb.length() > 0 ? sb.toString() : trimTrailingNewline(stdinText);
        return opts;
    }

    @NonNull
    public static VibrateOptions parseVibrate(@NonNull List<String> args) {
        VibrateOptions opts = new VibrateOptions();
        for (int i = 1; i < args.size(); i++) {
            String a = args.get(i);
            if ("-f".equals(a)) {
                opts.force = true;
            } else if ("-d".equals(a) && i + 1 < args.size()) {
                try {
                    long d = Long.parseLong(args.get(++i));
                    if (d > 0 && d <= 60_000L) opts.durationMs = d;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return opts;
    }

    @NonNull
    public static NotificationOptions parseNotification(@NonNull List<String> args, @NonNull String stdinText) {
        NotificationOptions opts = new NotificationOptions();
        boolean sawContent = false;
        for (int i = 1; i < args.size(); i++) {
            String a = args.get(i);
            if (("-t".equals(a) || "--title".equals(a)) && i + 1 < args.size()) {
                opts.title = args.get(++i);
            } else if (("-c".equals(a) || "--content".equals(a)) && i + 1 < args.size()) {
                opts.content = args.get(++i);
                sawContent = true;
            } else if (("-i".equals(a) || "--id".equals(a)) && i + 1 < args.size()) {
                opts.id = args.get(++i);
            } else if ("--priority".equals(a) && i + 1 < args.size()) {
                opts.priority = args.get(++i);
            } else if ("--ongoing".equals(a)) {
                opts.ongoing = true;
            }
        }
        if (!sawContent && !stdinText.isEmpty()) {
            opts.content = trimTrailingNewline(stdinText);
        }
        return opts;
    }

    @NonNull
    public static ShareOptions parseShare(@NonNull List<String> args, @NonNull String stdinText) {
        ShareOptions opts = new ShareOptions();
        for (int i = 1; i < args.size(); i++) {
            String a = args.get(i);
            if (("-a".equals(a) || "--action".equals(a)) && i + 1 < args.size()) {
                opts.action = args.get(++i);
            } else if (("-c".equals(a) || "--content-type".equals(a)) && i + 1 < args.size()) {
                opts.contentType = args.get(++i);
            } else if (("-t".equals(a) || "--title".equals(a)) && i + 1 < args.size()) {
                opts.title = args.get(++i);
            } else if (!a.startsWith("-")) {
                opts.filePath = a;
            }
        }
        if (opts.filePath == null) {
            opts.text = stdinText;
        }
        return opts;
    }

    @NonNull
    public static String trimTrailingNewline(@NonNull String s) {
        if (s.endsWith("\r\n")) return s.substring(0, s.length() - 2);
        if (s.endsWith("\n")) return s.substring(0, s.length() - 1);
        return s;
    }

    @NonNull
    public static String jsonEscape(@Nullable String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(java.util.Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    @NonNull
    public static String formatClipboardSetText(@NonNull List<String> args, @NonNull String stdinText) {
        if (args.size() <= 1) return stdinText;
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < args.size(); i++) {
            if (i > 1) sb.append(' ');
            sb.append(args.get(i));
        }
        return sb.toString();
    }

    @NonNull
    public static String buildShimScript(@NonNull String pkgName,
                                         @NonNull String apiBinPath,
                                         @NonNull String subcommand) {
        return "#!/bin/sh\n" +
            "# ghostty-api-shim-v1\n" +
            "GHOSTTY_API_SOCK=\"" + pkgName + ".api\" exec \"" + apiBinPath + "\" " + subcommand + " \"$@\"\n";
    }
}
