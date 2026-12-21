package com.termux.app.ghostty;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.shared.notification.NotificationUtils;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Centralized notification builder and alert dispatcher for Ghostty.
 * <ul>
 *   <li>Ongoing foreground notification with TokyoNight accent, InboxStyle session summary,
 *       and 3 actions (Wake Lock toggle, New Session, Exit).</li>
 *   <li>Separate "Ghostty Alerts" channel for bell and background session completion events,
 *       with per-session bell throttling (1 per 3 seconds).</li>
 * </ul>
 */
public final class GhosttyNotificationHelper {

    public static final String SESSIONS_CHANNEL_NAME = "Ghostty Sessions";
    public static final String ALERTS_CHANNEL_ID = "ghostty_alerts_channel";
    public static final String ALERTS_CHANNEL_NAME = "Ghostty Alerts";

    public static final int ACCENT_COLOR = 0xFF7AA2F7; // TokyoNight blue
    public static final String ACTION_NEW_SESSION =
        com.termux.shared.termux.TermuxConstants.TERMUX_PACKAGE_NAME + ".service_new_session";

    private static final int ALERT_NOTIFICATION_BASE_ID = 2000;
    private static final long BELL_THROTTLE_MS = 3000L;
    private static final int MAX_INBOX_LINES = 6;

    private static final Map<String, Long> sLastBellTimeMs = new ConcurrentHashMap<>();

    private GhosttyNotificationHelper() {}

    public static void setupChannels(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;

        NotificationUtils.setupNotificationChannel(
            context,
            TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID,
            SESSIONS_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW);

        NotificationUtils.setupNotificationChannel(
            context,
            ALERTS_CHANNEL_ID,
            ALERTS_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT);
    }

    @Nullable
    public static Notification buildOngoingNotification(
        @NonNull TermuxService service,
        @NonNull List<TermuxSession> sessions,
        int taskCount,
        boolean wakeLockHeld) {

        Resources res = service.getResources();
        int pendingFlags = immutableFlags(PendingIntent.FLAG_UPDATE_CURRENT);

        Intent openIntent = TermuxActivity.newInstance(service);
        PendingIntent contentIntent = PendingIntent.getActivity(service, 0, openIntent, pendingFlags);

        int sessionCount = sessions.size();
        StringBuilder summary = new StringBuilder();
        summary.append(sessionCount).append(sessionCount == 1 ? " session" : " sessions");
        if (taskCount > 0) {
            summary.append(" · ").append(taskCount).append(taskCount == 1 ? " task" : " tasks");
        }
        summary.append(" · ").append(wakeLockHeld ? "Wake lock on" : "Wake lock off");

        int priority = wakeLockHeld ? Notification.PRIORITY_HIGH : Notification.PRIORITY_LOW;
        String appTitle = res.getString(R.string.application_name);

        Notification.Builder builder = NotificationUtils.geNotificationBuilder(
            service,
            TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID,
            priority,
            appTitle,
            summary.toString(),
            null,
            contentIntent,
            null,
            NotificationUtils.NOTIFICATION_MODE_SILENT);
        if (builder == null) return null;

        builder.setShowWhen(false);
        builder.setSmallIcon(R.drawable.ic_tabler_terminal_2);
        builder.setColor(ACCENT_COLOR);
        builder.setOngoing(true);

        // Expanded InboxStyle listing active sessions (up to MAX_INBOX_LINES)
        if (!sessions.isEmpty()) {
            Notification.InboxStyle inbox = new Notification.InboxStyle();
            inbox.setBigContentTitle(appTitle + " — " + summary);
            int limit = Math.min(sessions.size(), MAX_INBOX_LINES);
            for (int i = 0; i < limit; i++) {
                inbox.addLine(formatSessionLine(sessions.get(i).getTerminalSession(), i + 1));
            }
            if (sessions.size() > MAX_INBOX_LINES) {
                inbox.setSummaryText("+" + (sessions.size() - MAX_INBOX_LINES) + " more session(s)");
            } else if (taskCount > 0) {
                inbox.setSummaryText(taskCount + (taskCount == 1 ? " background task" : " background tasks"));
            }
            builder.setStyle(inbox);
        }

        // Action 1: Wake Lock toggle
        String wakeAction = wakeLockHeld ? TERMUX_SERVICE.ACTION_WAKE_UNLOCK : TERMUX_SERVICE.ACTION_WAKE_LOCK;
        Intent wakeIntent = new Intent(service, TermuxService.class).setAction(wakeAction);
        String wakeTitle = res.getString(wakeLockHeld
            ? R.string.notification_action_wake_unlock
            : R.string.notification_action_wake_lock);
        int wakeIcon = wakeLockHeld ? android.R.drawable.ic_lock_idle_lock : android.R.drawable.ic_lock_lock;
        builder.addAction(wakeIcon, wakeTitle, PendingIntent.getService(service, 1, wakeIntent, pendingFlags));

        // Action 2: New Session
        Intent newSessionIntent = new Intent(service, TermuxService.class).setAction(ACTION_NEW_SESSION);
        builder.addAction(
            R.drawable.ic_tabler_plus,
            res.getString(R.string.action_new_session),
            PendingIntent.getService(service, 2, newSessionIntent, pendingFlags));

        // Action 3: Exit
        Intent exitIntent = new Intent(service, TermuxService.class).setAction(TERMUX_SERVICE.ACTION_STOP_SERVICE);
        builder.addAction(
            android.R.drawable.ic_delete,
            res.getString(R.string.notification_action_exit),
            PendingIntent.getService(service, 3, exitIntent, pendingFlags));

        return builder.build();
    }

    public static void postBellAlert(@NonNull Context context, @NonNull TerminalSession session, boolean appForeground) {
        if (!shouldPostAlert(context, appForeground)) return;

        String handle = session.mHandle != null ? session.mHandle : "default";
        long now = SystemClock.elapsedRealtime();
        Long last = sLastBellTimeMs.get(handle);
        if (last != null && (now - last) < BELL_THROTTLE_MS) {
            return;
        }
        sLastBellTimeMs.put(handle, now);

        String title = formatSessionTitle(session, 0);
        String body = "Terminal bell";
        postAlert(context, alertIdFor(handle, 1), title, body);
    }

    public static void postSessionFinishedAlert(@NonNull Context context, @NonNull TerminalSession session, int exitCode, boolean appForeground) {
        if (!shouldPostAlert(context, appForeground)) return;

        String handle = session.mHandle != null ? session.mHandle : "default";
        String title = formatSessionTitle(session, 0) + " finished";
        String body = exitCode == 0 ? "Exited cleanly (code 0)" : "Exited with code " + exitCode;
        postAlert(context, alertIdFor(handle, 2), title, body);
    }

    private static boolean shouldPostAlert(@NonNull Context context, boolean appForeground) {
        if (!appForeground) return true;
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && !pm.isInteractive();
    }

    private static void postAlert(@NonNull Context context, int notificationId, @NonNull String title, @NonNull String body) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        int pendingFlags = immutableFlags(PendingIntent.FLAG_UPDATE_CURRENT);
        Intent openIntent = TermuxActivity.newInstance(context);
        PendingIntent contentIntent = PendingIntent.getActivity(context, notificationId, openIntent, pendingFlags);

        Notification.Builder builder = NotificationUtils.geNotificationBuilder(
            context,
            ALERTS_CHANNEL_ID,
            Notification.PRIORITY_DEFAULT,
            title,
            body,
            null,
            contentIntent,
            null,
            NotificationUtils.NOTIFICATION_MODE_SILENT);
        if (builder == null) return;

        builder.setSmallIcon(R.drawable.ic_tabler_terminal_2);
        builder.setColor(ACCENT_COLOR);
        builder.setAutoCancel(true);
        builder.setShowWhen(true);

        nm.notify(notificationId, builder.build());
    }

    @NonNull
    private static String formatSessionLine(@NonNull TerminalSession session, int index) {
        String title = formatSessionTitle(session, index);
        String cwd = shortenHome(session.getCwd());
        if (!TextUtils.isEmpty(cwd)) {
            return title + " · " + cwd;
        }
        return title;
    }

    @NonNull
    private static String formatSessionTitle(@NonNull TerminalSession session, int index) {
        String title = session.getTitle();
        if (!TextUtils.isEmpty(title)) {
            return title;
        }
        return index > 0 ? "Session " + index : "Ghostty Session";
    }

    @Nullable
    private static String shortenHome(@Nullable String path) {
        if (TextUtils.isEmpty(path)) return null;
        String home = TermuxConstants.TERMUX_HOME_DIR_PATH;
        if (!TextUtils.isEmpty(home) && path.startsWith(home)) {
            return "~" + path.substring(home.length());
        }
        return path;
    }

    private static int alertIdFor(@NonNull String handle, int kind) {
        return ALERT_NOTIFICATION_BASE_ID + ((Math.abs(handle.hashCode()) % 1000) * 2) + kind;
    }

    private static int immutableFlags(int baseFlags) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return baseFlags | PendingIntent.FLAG_IMMUTABLE;
        }
        return baseFlags;
    }
}
