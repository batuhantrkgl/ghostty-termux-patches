package com.termux.app.ghostty;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;

import androidx.annotation.NonNull;

import com.termux.R;
import com.termux.app.RunCommandService;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.RUN_COMMAND_SERVICE;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Built-in Termux:Widget replacement: home-screen AppWidget listing up to 5 executable
 * scripts from {@code ~/.shortcuts/} (foreground terminal) and {@code ~/.shortcuts/tasks/}
 * (background).
 */
public class GhosttyShortcutWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_REFRESH =
        TermuxConstants.TERMUX_PACKAGE_NAME + ".WIDGET_REFRESH_SHORTCUTS";

    private static final int MAX_ROWS = 5;
    private static final int[] ROW_IDS = {
        R.id.widget_shortcut_1,
        R.id.widget_shortcut_2,
        R.id.widget_shortcut_3,
        R.id.widget_shortcut_4,
        R.id.widget_shortcut_5
    };

    public static final class ShortcutEntry {
        @NonNull public final File file;
        public final boolean background;

        public ShortcutEntry(@NonNull File file, boolean background) {
            this.file = file;
            this.background = background;
        }
    }

    @NonNull
    public static List<ShortcutEntry> listShortcuts(@NonNull File homeDir, int limit) {
        List<ShortcutEntry> out = new ArrayList<>();
        File fgDir = new File(homeDir, ".shortcuts");
        for (File f : GhosttyBootRunner.listRunnableScripts(fgDir)) {
            if (out.size() >= limit) return out;
            out.add(new ShortcutEntry(f, false));
        }
        File bgDir = new File(fgDir, "tasks");
        for (File f : GhosttyBootRunner.listRunnableScripts(bgDir)) {
            if (out.size() >= limit) return out;
            out.add(new ShortcutEntry(f, true));
        }
        return out;
    }

    @Override
    public void onUpdate(@NonNull Context context,
                         @NonNull AppWidgetManager appWidgetManager,
                         @NonNull int[] appWidgetIds) {
        for (int widgetId : appWidgetIds) {
            updateWidget(context, appWidgetManager, widgetId);
        }
    }

    @Override
    public void onReceive(@NonNull Context context, @NonNull Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_REFRESH.equals(intent.getAction())) {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(context, GhosttyShortcutWidgetProvider.class));
            onUpdate(context, mgr, ids);
        }
    }

    private static void updateWidget(@NonNull Context context,
                                     @NonNull AppWidgetManager mgr,
                                     int widgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_ghostty_shortcuts);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }

        Intent openApp = TermuxActivity.newInstance(context);
        views.setOnClickPendingIntent(R.id.widget_header_title,
            PendingIntent.getActivity(context, 900, openApp, flags));

        Intent refresh = new Intent(context, GhosttyShortcutWidgetProvider.class).setAction(ACTION_REFRESH);
        views.setOnClickPendingIntent(R.id.widget_btn_refresh,
            PendingIntent.getBroadcast(context, 901, refresh, flags));

        List<ShortcutEntry> entries = listShortcuts(new File(TermuxConstants.TERMUX_HOME_DIR_PATH), MAX_ROWS);
        views.setViewVisibility(R.id.widget_empty_hint, entries.isEmpty() ? View.VISIBLE : View.GONE);

        for (int i = 0; i < MAX_ROWS; i++) {
            int rowId = ROW_IDS[i];
            if (i < entries.size()) {
                ShortcutEntry entry = entries.get(i);
                String label = (entry.background ? "bg · " : "› ") + entry.file.getName();
                views.setTextViewText(rowId, label);
                views.setViewVisibility(rowId, View.VISIBLE);

                Intent cmdIntent = new Intent(context, RunCommandService.class);
                cmdIntent.setAction(RUN_COMMAND_SERVICE.ACTION_RUN_COMMAND);
                cmdIntent.putExtra(RUN_COMMAND_SERVICE.EXTRA_COMMAND_PATH, entry.file.getAbsolutePath());
                cmdIntent.putExtra(RUN_COMMAND_SERVICE.EXTRA_WORKDIR, TermuxConstants.TERMUX_HOME_DIR_PATH);
                cmdIntent.putExtra(RUN_COMMAND_SERVICE.EXTRA_BACKGROUND, entry.background);
                cmdIntent.putExtra(RUN_COMMAND_SERVICE.EXTRA_COMMAND_LABEL, entry.file.getName());

                PendingIntent pi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? PendingIntent.getForegroundService(context, 910 + i, cmdIntent, flags)
                    : PendingIntent.getService(context, 910 + i, cmdIntent, flags);
                views.setOnClickPendingIntent(rowId, pi);
            } else {
                views.setViewVisibility(rowId, View.GONE);
            }
        }
        mgr.updateAppWidget(widgetId, views);
    }
}
