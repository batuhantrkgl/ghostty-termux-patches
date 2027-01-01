package com.termux.app.ghostty;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.annotation.NonNull;

import com.termux.app.RunCommandService;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.RUN_COMMAND_SERVICE;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Built-in Termux:Boot replacement: runs executable scripts in {@code ~/.termux/boot/}
 * at device boot when explicitly opted in via Ghostty Settings.
 */
public final class GhosttyBootRunner {

    private static final String LOG_TAG = "GhosttyBootRunner";
    private static final String PREFS_NAME = "ghostty_prefs";
    private static final String KEY_BOOT_ENABLED = "run_boot_scripts";

    private GhosttyBootRunner() {}

    public static boolean isBootEnabled(@NonNull Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getBoolean(KEY_BOOT_ENABLED, false);
    }

    public static void setBootEnabled(@NonNull Context context, boolean enabled) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BOOT_ENABLED, enabled)
            .apply();
    }

    @NonNull
    public static File getBootDir() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".termux/boot");
    }

    /**
     * Pure helper returning sorted executable regular non-hidden files inside {@code dir}.
     */
    @NonNull
    public static List<File> listRunnableScripts(@NonNull File dir) {
        List<File> result = new ArrayList<>();
        if (!dir.isDirectory()) return result;
        File[] files = dir.listFiles();
        if (files == null) return result;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isFile() && f.canExecute()) {
                result.add(f);
            }
        }
        return result;
    }

    public static void onBootCompleted(@NonNull Context context) {
        if (!isBootEnabled(context)) return;
        List<File> scripts = listRunnableScripts(getBootDir());
        if (scripts.isEmpty()) return;

        Logger.logInfo(LOG_TAG, "Running " + scripts.size() + " ~/.termux/boot script(s)");
        for (File script : scripts) {
            Intent intent = new Intent(context, RunCommandService.class);
            intent.setAction(RUN_COMMAND_SERVICE.ACTION_RUN_COMMAND);
            intent.putExtra(RUN_COMMAND_SERVICE.EXTRA_COMMAND_PATH, script.getAbsolutePath());
            intent.putExtra(RUN_COMMAND_SERVICE.EXTRA_WORKDIR, TermuxConstants.TERMUX_HOME_DIR_PATH);
            intent.putExtra(RUN_COMMAND_SERVICE.EXTRA_BACKGROUND, true);
            intent.putExtra(RUN_COMMAND_SERVICE.EXTRA_COMMAND_LABEL, "Boot: " + script.getName());
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent);
                } else {
                    context.startService(intent);
                }
            } catch (Exception e) {
                Logger.logError(LOG_TAG, "Failed launching boot script " + script.getName() + ": " + e.getMessage());
            }
        }
    }
}
