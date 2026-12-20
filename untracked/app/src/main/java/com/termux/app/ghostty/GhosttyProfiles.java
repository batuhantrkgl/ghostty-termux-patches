package com.termux.app.ghostty;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Zero-dependency store for saved SSH and quick-command profiles at
 * {@code ~/.config/ghostty/profiles.conf} (one {@code name<TAB>command} entry per line).
 * <p>
 * Using a simple tab-delimited format keeps it readable, editable in {@code nano},
 * and 100% testable on plain JVM without Android's stubbed {@code org.json}.
 */
public final class GhosttyProfiles {

    public static final String PROFILES_SUBPATH = ".config/ghostty/profiles.conf";

    public static final class Profile {
        @NonNull public final String name;
        @NonNull public final String command;

        public Profile(@NonNull String name, @NonNull String command) {
            this.name = name;
            this.command = command;
        }
    }

    private GhosttyProfiles() {}

    @NonNull
    public static File getDefaultProfilesFile() {
        File cfg = GhosttyConfig.getDefaultConfigFile();
        return new File(cfg.getParentFile(), "profiles.conf");
    }

    @NonNull
    public static List<Profile> parse(@Nullable String content) {
        List<Profile> list = new ArrayList<>();
        if (content == null || content.isEmpty()) return list;

        String[] lines = content.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            String name = line.substring(0, tab).trim();
            String command = line.substring(tab + 1).trim();
            if (!name.isEmpty() && !command.isEmpty()) {
                list.add(new Profile(name, command));
            }
        }
        return list;
    }

    @NonNull
    public static String serialize(@NonNull List<Profile> profiles) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Ghostty quick profiles (format: name<TAB>command)\n");
        for (Profile p : profiles) {
            String cleanName = p.name.replace('\t', ' ').replace('\n', ' ').trim();
            String cleanCmd = p.command.replace('\n', ' ').trim();
            if (!cleanName.isEmpty() && !cleanCmd.isEmpty()) {
                sb.append(cleanName).append('\t').append(cleanCmd).append('\n');
            }
        }
        return sb.toString();
    }

    @NonNull
    public static List<Profile> load(@Nullable File file) throws IOException {
        if (file == null || !file.isFile()) return new ArrayList<>();
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int read = 0;
            while (read < buf.length) {
                int n = in.read(buf, read, buf.length - read);
                if (n < 0) break;
                read += n;
            }
            return parse(new String(buf, 0, read, StandardCharsets.UTF_8));
        }
    }

    public static void save(@NonNull File file, @NonNull List<Profile> profiles) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create profiles directory: " + parent.getAbsolutePath());
        }
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            out.write(serialize(profiles).getBytes(StandardCharsets.UTF_8));
        }
    }
}
