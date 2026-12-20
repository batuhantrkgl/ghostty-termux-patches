package com.termux.app.ghostty;

import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;

import org.junit.Assert;
import org.junit.Test;

/**
 * Contract tests for {@link GhosttyNotificationHelper} constants.
 */
public class GhosttyNotificationHelperTest {

    @Test public void sessionsChannelName_isGhosttyBranded() {
        Assert.assertEquals("Ghostty Sessions", GhosttyNotificationHelper.SESSIONS_CHANNEL_NAME);
    }

    @Test public void alertsChannelName_isGhosttyBranded() {
        Assert.assertEquals("Ghostty Alerts", GhosttyNotificationHelper.ALERTS_CHANNEL_NAME);
    }

    @Test public void alertsChannelId_differsFromSessionsChannelId() {
        Assert.assertNotEquals(
            TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID,
            GhosttyNotificationHelper.ALERTS_CHANNEL_ID);
    }

    @Test public void alertsChannelId_isNonEmpty() {
        Assert.assertFalse(GhosttyNotificationHelper.ALERTS_CHANNEL_ID.trim().isEmpty());
    }

    @Test public void accentColor_isOpaqueTokyoNightBlue() {
        Assert.assertEquals(0xFF7AA2F7, GhosttyNotificationHelper.ACCENT_COLOR);
        Assert.assertEquals(0xFF, (GhosttyNotificationHelper.ACCENT_COLOR >>> 24) & 0xFF);
    }

    @Test public void actionNewSession_isNonEmpty() {
        Assert.assertFalse(GhosttyNotificationHelper.ACTION_NEW_SESSION.trim().isEmpty());
    }

    @Test public void actionNewSession_differsFromStopAction() {
        Assert.assertNotEquals(TERMUX_SERVICE.ACTION_STOP_SERVICE, GhosttyNotificationHelper.ACTION_NEW_SESSION);
    }

    @Test public void actionNewSession_differsFromWakeLockAction() {
        Assert.assertNotEquals(TERMUX_SERVICE.ACTION_WAKE_LOCK, GhosttyNotificationHelper.ACTION_NEW_SESSION);
    }

    @Test public void actionNewSession_differsFromWakeUnlockAction() {
        Assert.assertNotEquals(TERMUX_SERVICE.ACTION_WAKE_UNLOCK, GhosttyNotificationHelper.ACTION_NEW_SESSION);
    }

    @Test public void actionNewSession_differsFromServiceExecuteAction() {
        Assert.assertNotEquals(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE, GhosttyNotificationHelper.ACTION_NEW_SESSION);
    }
}
