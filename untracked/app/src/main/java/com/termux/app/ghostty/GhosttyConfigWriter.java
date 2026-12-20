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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Updates specific keys in {@code ~/.config/ghostty/config} in place while preserving
 * comments, blank lines, ordering, and unknown keys.
 */
public final class GhosttyConfigWriter {

    private GhosttyConfigWriter() {}

    /**
     * Updates {@code key = value} entries in {@code existingContent} in place.
     * Passing a {@code null} value removes existing lines for that key.
     * Keys not yet present (with non-null values) are appended at the end.
     */
    @NonNull
    public static String applyUpdates(@NonNull String existingContent, @NonNull Map<String, String> updates) {
        if (updates.isEmpty()) {
            return existingContent;
        }

        String[] rawLines = existingContent.isEmpty()
            ? new String[0]
            : existingContent.split("\n", -1);

        // Trim a single trailing empty element produced by split when content ends with '\n'.
        int lineCount = rawLines.length;
        if (lineCount > 0 && rawLines[lineCount - 1].isEmpty() && existingContent.endsWith("\n")) {
            lineCount--;
        }

        Map<String, String> pending = new LinkedHashMap<>(updates);
        List<String> outLines = new ArrayList<>(lineCount + pending.size());

        for (int i = 0; i < lineCount; i++) {
            String line = rawLines[i];
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                int eqIdx = trimmed.indexOf('=');
                if (eqIdx > 0) {
                    String key = trimmed.substring(0, eqIdx).trim();
                    if (pending.containsKey(key)) {
                        String newValue = pending.remove(key);
                        if (newValue != null) {
                            outLines.add(key + " = " + formatValue(newValue));
                        }
                        // If newValue is null, omit this line (removes the key).
                        continue;
                    }
                }
            }
            outLines.add(line);
        }

        for (Map.Entry<String, String> entry : pending.entrySet()) {
            if (entry.getValue() != null) {
                outLines.add(entry.getKey() + " = " + formatValue(entry.getValue()));
            }
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < outLines.size(); i++) {
            sb.append(outLines.get(i)).append('\n');
        }
        return sb.toString();
    }

    public static void updateFile(@NonNull File configFile, @NonNull Map<String, String> updates) throws IOException {
        File parent = configFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create config directory: " + parent.getAbsolutePath());
        }
        String existing = "";
        if (configFile.isFile()) {
            try (InputStream in = new FileInputStream(configFile)) {
                byte[] buf = new byte[(int) configFile.length()];
                int read = 0;
                while (read < buf.length) {
                    int n = in.read(buf, read, buf.length - read);
                    if (n < 0) break;
                    read += n;
                }
                existing = new String(buf, 0, read, StandardCharsets.UTF_8);
            }
        }
        String updated = applyUpdates(existing, updates);
        try (FileOutputStream out = new FileOutputStream(configFile, false)) {
            out.write(updated.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void setKey(@NonNull File configFile, @NonNull String key, @Nullable String value) throws IOException {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(key, value);
        updateFile(configFile, map);
    }

    @NonNull
    private static String formatValue(@NonNull String value) {
        String trimmed = value.trim();
        if (trimmed.contains(" ") && !trimmed.startsWith("\"") && !trimmed.startsWith("'")) {
            return "\"" + trimmed + "\"";
        }
        return trimmed;
    }
}
