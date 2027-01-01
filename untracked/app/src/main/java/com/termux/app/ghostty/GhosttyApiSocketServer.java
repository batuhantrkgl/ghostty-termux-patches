package com.termux.app.ghostty;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.termux.R;
import com.termux.app.ghostty.GhosttyApiProtocol.NotificationOptions;
import com.termux.app.ghostty.GhosttyApiProtocol.Request;
import com.termux.app.ghostty.GhosttyApiProtocol.Response;
import com.termux.app.ghostty.GhosttyApiProtocol.ShareOptions;
import com.termux.app.ghostty.GhosttyApiProtocol.ToastOptions;
import com.termux.app.ghostty.GhosttyApiProtocol.VibrateOptions;
import com.termux.shared.logger.Logger;
import com.termux.shared.notification.NotificationUtils;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Built-in Unix domain socket IPC server providing core Termux:API commands
 * directly inside Ghostty's own UID/package (no separate Termux:API APK needed).
 *
 * Uses an abstract {@link LocalServerSocket} named {@code <package>.api} and verifies
 * kernel peer credentials ({@code uid == Process.myUid()}) on every connection.
 */
public final class GhosttyApiSocketServer {

    private static final String LOG_TAG = "GhosttyApiSocketServer";
    private static final int NOTIFICATION_TAG_ID = 0;

    public static final String[] SUPPORTED_COMMANDS = {
        "api-status",
        "clipboard-get",
        "clipboard-set",
        "toast",
        "vibrate",
        "notification",
        "notification-remove",
        "battery-status",
        "volume",
        "brightness",
        "open-url",
        "share"
    };

    private static volatile boolean sRunning = false;
    private static LocalServerSocket sServerSocket;
    private static ExecutorService sExecutor;

    private GhosttyApiSocketServer() {}

    @NonNull
    public static String getSocketName() {
        return TermuxConstants.TERMUX_PACKAGE_NAME + ".api";
    }

    public static synchronized void start(@NonNull Context context) {
        if (sRunning) return;
        final Context appCtx = context.getApplicationContext();
        GhosttyNotificationHelper.setupChannels(appCtx);
        final String sockName = getSocketName();
        try {
            sServerSocket = new LocalServerSocket(sockName);
        } catch (IOException e) {
            Logger.logError(LOG_TAG, "Failed binding abstract socket " + sockName + ": " + e.getMessage());
            return;
        }
        sRunning = true;
        sExecutor = Executors.newCachedThreadPool();
        Thread acceptThread = new Thread(() -> acceptLoop(appCtx), "GhosttyApiAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        Logger.logInfo(LOG_TAG, "Listening on abstract socket @" + sockName);
    }

    public static synchronized void stop() {
        sRunning = false;
        if (sServerSocket != null) {
            try {
                sServerSocket.close();
            } catch (IOException ignored) {
            }
            sServerSocket = null;
        }
        if (sExecutor != null) {
            sExecutor.shutdownNow();
            sExecutor = null;
        }
    }

    private static void acceptLoop(@NonNull Context context) {
        final int myUid = Process.myUid();
        while (sRunning) {
            LocalServerSocket srv = sServerSocket;
            if (srv == null) break;
            try {
                final LocalSocket client = srv.accept();
                int peerUid = client.getPeerCredentials().getUid();
                if (peerUid != myUid) {
                    Logger.logWarn(LOG_TAG, "Rejected API client with unexpected uid=" + peerUid);
                    closeQuietly(client);
                    continue;
                }
                ExecutorService exec = sExecutor;
                if (exec != null && !exec.isShutdown()) {
                    exec.execute(() -> handleClient(context, client));
                } else {
                    closeQuietly(client);
                }
            } catch (IOException e) {
                if (sRunning) {
                    Logger.logError(LOG_TAG, "Accept error: " + e.getMessage());
                }
            }
        }
    }

    private static void handleClient(@NonNull Context context, @NonNull LocalSocket client) {
        try {
            Request req = GhosttyApiProtocol.readRequest(client.getInputStream());
            Response resp = dispatch(context, req);
            GhosttyApiProtocol.writeResponse(client.getOutputStream(), resp);
        } catch (Exception e) {
            Logger.logError(LOG_TAG, "Request error: " + e.getMessage());
            try {
                GhosttyApiProtocol.writeResponse(client.getOutputStream(),
                    Response.error(1, "ghostty-api: " + e.getMessage()));
            } catch (IOException ignored) {
            }
        } finally {
            closeQuietly(client);
        }
    }

    @NonNull
    private static Response dispatch(@NonNull Context context, @NonNull Request req) {
        String cmd = req.command();
        switch (cmd) {
            case "api-status":
                return handleApiStatus();
            case "clipboard-get":
                return handleClipboardGet(context);
            case "clipboard-set":
                return handleClipboardSet(context, req.args, req.stdinUtf8());
            case "toast":
                return handleToast(context, req.args, req.stdinUtf8());
            case "vibrate":
                return handleVibrate(context, req.args);
            case "notification":
                return handleNotification(context, req.args, req.stdinUtf8());
            case "notification-remove":
                return handleNotificationRemove(context, req.args);
            case "battery-status":
                return handleBatteryStatus(context);
            case "volume":
                return handleVolume(context, req.args);
            case "brightness":
                return handleBrightness(context, req.args);
            case "open-url":
                return handleOpenUrl(context, req.args);
            case "share":
                return handleShare(context, req.args, req.stdinUtf8());
            default:
                return Response.error(2, "ghostty-api: unknown command: " + cmd);
        }
    }

    @NonNull
    private static Response handleApiStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"builtin\": true,\n  \"socket\": \"@")
          .append(GhosttyApiProtocol.jsonEscape(getSocketName()))
          .append("\",\n  \"commands\": [");
        for (int i = 0; i < SUPPORTED_COMMANDS.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append('"').append(SUPPORTED_COMMANDS[i]).append('"');
        }
        sb.append("]\n}\n");
        return Response.ok(sb.toString());
    }

    @NonNull
    private static Response handleClipboardGet(@NonNull Context context) {
        AtomicReference<String> result = new AtomicReference<>("");
        AtomicReference<Exception> err = new AtomicReference<>();
        boolean ok = runOnMainAndWait(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData clip = cm.getPrimaryClip();
                    if (clip != null && clip.getItemCount() > 0) {
                        CharSequence text = clip.getItemAt(0).coerceToText(context);
                        if (text != null) result.set(text.toString());
                    }
                }
            } catch (Exception e) {
                err.set(e);
            }
        });
        if (!ok) return Response.error(1, "Clipboard read timed out");
        if (err.get() != null) return Response.error(1, "Clipboard read failed: " + err.get().getMessage());
        return Response.ok(result.get());
    }

    @NonNull
    private static Response handleClipboardSet(@NonNull Context context,
                                               @NonNull List<String> args,
                                               @NonNull String stdinText) {
        final String text = GhosttyApiProtocol.formatClipboardSetText(args, stdinText);
        AtomicReference<Exception> err = new AtomicReference<>();
        boolean ok = runOnMainAndWait(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) {
                    err.set(new IllegalStateException("ClipboardManager unavailable"));
                    return;
                }
                cm.setPrimaryClip(ClipData.newPlainText("Ghostty", text));
            } catch (Exception e) {
                err.set(e);
            }
        });
        if (!ok) return Response.error(1, "Clipboard write timed out");
        if (err.get() != null) return Response.error(1, "Clipboard write failed: " + err.get().getMessage());
        return Response.ok();
    }

    @NonNull
    private static Response handleToast(@NonNull Context context,
                                        @NonNull List<String> args,
                                        @NonNull String stdinText) {
        ToastOptions opts = GhosttyApiProtocol.parseToast(args, stdinText);
        if (opts.text.isEmpty()) return Response.error(2, "usage: termux-toast [-s] [-g top|middle|bottom] <text>");
        new Handler(Looper.getMainLooper()).post(() -> {
            Toast toast = Toast.makeText(context, opts.text,
                opts.shortDuration ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG);
            int g = Gravity.BOTTOM;
            if ("top".equalsIgnoreCase(opts.gravity)) g = Gravity.TOP;
            else if ("middle".equalsIgnoreCase(opts.gravity) || "center".equalsIgnoreCase(opts.gravity)) g = Gravity.CENTER;
            toast.setGravity(g, 0, g == Gravity.CENTER ? 0 : 96);
            toast.show();
        });
        return Response.ok();
    }

    @NonNull
    private static Response handleVibrate(@NonNull Context context, @NonNull List<String> args) {
        VibrateOptions opts = GhosttyApiProtocol.parseVibrate(args);
        Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator == null || !vibrator.hasVibrator()) {
            return Response.error(1, "No vibrator available on this device");
        }
        AudioAttributes attrs = opts.force ? new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build() : null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            VibrationEffect effect = VibrationEffect.createOneShot(opts.durationMs, VibrationEffect.DEFAULT_AMPLITUDE);
            if (attrs != null) vibrator.vibrate(effect, attrs);
            else vibrator.vibrate(effect);
        } else {
            //noinspection deprecation
            if (attrs != null) vibrator.vibrate(opts.durationMs, attrs);
            //noinspection deprecation
            else vibrator.vibrate(opts.durationMs);
        }
        return Response.ok();
    }

    @NonNull
    private static Response handleNotification(@NonNull Context context,
                                               @NonNull List<String> args,
                                               @NonNull String stdinText) {
        NotificationOptions opts = GhosttyApiProtocol.parseNotification(args, stdinText);
        int priority = Notification.PRIORITY_DEFAULT;
        if ("high".equalsIgnoreCase(opts.priority) || "max".equalsIgnoreCase(opts.priority)) {
            priority = Notification.PRIORITY_HIGH;
        } else if ("low".equalsIgnoreCase(opts.priority)) {
            priority = Notification.PRIORITY_LOW;
        } else if ("min".equalsIgnoreCase(opts.priority)) {
            priority = Notification.PRIORITY_MIN;
        }
        Notification.Builder builder = NotificationUtils.geNotificationBuilder(
            context,
            GhosttyNotificationHelper.ALERTS_CHANNEL_ID,
            priority,
            opts.title.isEmpty() ? "Ghostty" : opts.title,
            opts.content,
            opts.content,
            null,
            null,
            NotificationUtils.NOTIFICATION_MODE_SILENT);
        if (builder == null) return Response.error(1, "Failed building notification");
        builder.setSmallIcon(R.drawable.ic_tabler_terminal_2);
        builder.setColor(GhosttyNotificationHelper.ACCENT_COLOR);
        builder.setOngoing(opts.ongoing);
        builder.setAutoCancel(!opts.ongoing);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return Response.error(1, "NotificationManager unavailable");
        nm.notify(opts.id, NOTIFICATION_TAG_ID, builder.build());
        return Response.ok();
    }

    @NonNull
    private static Response handleNotificationRemove(@NonNull Context context, @NonNull List<String> args) {
        if (args.size() < 2) return Response.error(2, "usage: termux-notification-remove <id>");
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return Response.error(1, "NotificationManager unavailable");
        nm.cancel(args.get(1), NOTIFICATION_TAG_ID);
        return Response.ok();
    }

    @NonNull
    private static Response handleBatteryStatus(@NonNull Context context) {
        Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) return Response.error(1, "Battery status unavailable");

        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int pct = (level >= 0 && scale > 0) ? (int) Math.round((level * 100.0) / scale) : -1;
        double temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;

        String health;
        switch (battery.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
            case BatteryManager.BATTERY_HEALTH_GOOD: health = "GOOD"; break;
            case BatteryManager.BATTERY_HEALTH_OVERHEAT: health = "OVERHEAT"; break;
            case BatteryManager.BATTERY_HEALTH_DEAD: health = "DEAD"; break;
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: health = "OVER_VOLTAGE"; break;
            case BatteryManager.BATTERY_HEALTH_COLD: health = "COLD"; break;
            default: health = "UNKNOWN"; break;
        }

        String plugged;
        switch (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            case BatteryManager.BATTERY_PLUGGED_AC: plugged = "PLUGGED_AC"; break;
            case BatteryManager.BATTERY_PLUGGED_USB: plugged = "PLUGGED_USB"; break;
            case BatteryManager.BATTERY_PLUGGED_WIRELESS: plugged = "PLUGGED_WIRELESS"; break;
            default: plugged = "UNPLUGGED"; break;
        }

        String status;
        switch (battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            case BatteryManager.BATTERY_STATUS_CHARGING: status = "CHARGING"; break;
            case BatteryManager.BATTERY_STATUS_DISCHARGING: status = "DISCHARGING"; break;
            case BatteryManager.BATTERY_STATUS_FULL: status = "FULL"; break;
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: status = "NOT_CHARGING"; break;
            default: status = "UNKNOWN"; break;
        }

        BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        int currentUa = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) : 0;

        String json = String.format(Locale.US,
            "{\n" +
            "  \"health\": \"%s\",\n" +
            "  \"percentage\": %d,\n" +
            "  \"plugged\": \"%s\",\n" +
            "  \"status\": \"%s\",\n" +
            "  \"temperature\": %.1f,\n" +
            "  \"current\": %d\n" +
            "}\n",
            health, pct, plugged, status, temp, currentUa);
        return Response.ok(json);
    }

    @NonNull
    private static Response handleVolume(@NonNull Context context, @NonNull List<String> args) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return Response.error(1, "AudioManager unavailable");

        String[] names = {"alarm", "call", "music", "notification", "ring", "system"};
        int[] streams = {
            AudioManager.STREAM_ALARM, AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_RING, AudioManager.STREAM_SYSTEM
        };

        if (args.size() < 2) {
            StringBuilder sb = new StringBuilder("[\n");
            for (int i = 0; i < names.length; i++) {
                if (i > 0) sb.append(",\n");
                sb.append(String.format(Locale.US,
                    "  {\"stream\": \"%s\", \"volume\": %d, \"max_volume\": %d}",
                    names[i], am.getStreamVolume(streams[i]), am.getStreamMaxVolume(streams[i])));
            }
            sb.append("\n]\n");
            return Response.ok(sb.toString());
        }

        if (args.size() < 3) {
            return Response.error(2, "usage: termux-volume [<stream> <volume>]");
        }
        String target = args.get(1).toLowerCase(Locale.US);
        int idx = -1;
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(target)) { idx = i; break; }
        }
        if (idx < 0) return Response.error(2, "Unknown stream: " + target);
        try {
            int vol = Integer.parseInt(args.get(2));
            int max = am.getStreamMaxVolume(streams[idx]);
            vol = Math.max(0, Math.min(max, vol));
            am.setStreamVolume(streams[idx], vol, 0);
            return Response.ok();
        } catch (NumberFormatException e) {
            return Response.error(2, "Invalid volume: " + args.get(2));
        }
    }

    @NonNull
    private static Response handleBrightness(@NonNull Context context, @NonNull List<String> args) {
        if (args.size() < 2) return Response.error(2, "usage: termux-brightness <0-255|auto>");
        if (!Settings.System.canWrite(context)) {
            return Response.error(1, "Grant 'Modify system settings' permission to Ghostty first");
        }
        String val = args.get(1).trim().toLowerCase(Locale.US);
        if ("auto".equals(val)) {
            Settings.System.putInt(context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
            return Response.ok();
        }
        try {
            int level = Math.max(0, Math.min(255, Integer.parseInt(val)));
            Settings.System.putInt(context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS, level);
            return Response.ok();
        } catch (NumberFormatException e) {
            return Response.error(2, "Invalid brightness value: " + val);
        }
    }

    @NonNull
    private static Response handleOpenUrl(@NonNull Context context, @NonNull List<String> args) {
        if (args.size() < 2 || args.get(1).trim().isEmpty()) {
            return Response.error(2, "usage: termux-open-url <url>");
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(args.get(1).trim()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            return Response.ok();
        } catch (Exception e) {
            return Response.error(1, "Failed opening URL: " + e.getMessage());
        }
    }

    @NonNull
    private static Response handleShare(@NonNull Context context,
                                        @NonNull List<String> args,
                                        @NonNull String stdinText) {
        ShareOptions opts = GhosttyApiProtocol.parseShare(args, stdinText);
        String action;
        if ("view".equalsIgnoreCase(opts.action)) action = Intent.ACTION_VIEW;
        else if ("edit".equalsIgnoreCase(opts.action)) action = Intent.ACTION_EDIT;
        else action = Intent.ACTION_SEND;

        Intent intent = new Intent(action);
        if (opts.filePath != null) {
            File f = new File(opts.filePath);
            if (!f.exists()) return Response.error(1, "File not found: " + opts.filePath);
            Uri uri = Uri.parse("content://" + TermuxConstants.TERMUX_FILE_SHARE_URI_AUTHORITY + f.getAbsolutePath());
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (Intent.ACTION_SEND.equals(action)) {
                intent.setType(opts.contentType);
                intent.putExtra(Intent.EXTRA_STREAM, uri);
            } else {
                intent.setDataAndType(uri, opts.contentType);
            }
        } else {
            intent.setType(opts.contentType);
            intent.putExtra(Intent.EXTRA_TEXT, opts.text);
        }
        if (!opts.title.isEmpty()) intent.putExtra(Intent.EXTRA_TITLE, opts.title);

        Intent chooser = Intent.createChooser(intent, opts.title.isEmpty() ? null : opts.title);
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(chooser);
            return Response.ok();
        } catch (Exception e) {
            return Response.error(1, "Share failed: " + e.getMessage());
        }
    }

    private static boolean runOnMainAndWait(@NonNull Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
            return true;
        }
        CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                r.run();
            } finally {
                latch.countDown();
            }
        });
        try {
            return latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void closeQuietly(@NonNull LocalSocket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
