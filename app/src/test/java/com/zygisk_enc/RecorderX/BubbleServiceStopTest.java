package com.zygisk_enc.RecorderX;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BubbleServiceStopTest {
    private static final int START_ID = 7;
    private static final String IDLE_CHANNEL = "bubble_channel_v2";

    private ServiceController<RecorderService> controller;

    @Before
    public void setUp() {
        RecorderService.resetForTesting();
        controller = Robolectric.buildService(RecorderService.class).create();
        new SettingsManager(controller.get()).setFloatingControlEnabled(false);
    }

    @After
    public void tearDown() {
        controller.destroy();
        RecorderService.resetForTesting();
    }

    @Test
    public void bubbleTurnedOffBeforeItStartsStillGoesForeground() {
        startWith(new Intent(RecorderService.ACTION_SYNC_BUBBLE));
        assertWentForegroundThenStopped();
    }

    @Test
    public void emptyRestartStillGoesForegroundAndStopsOnlyItsOwnStart() {
        startWith(null);
        assertWentForegroundThenStopped();
    }

    private void startWith(Intent intent) {
        controller.get().onStartCommand(intent, 0, START_ID);
    }

    private void assertWentForegroundThenStopped() {
        RecorderService service = controller.get();
        ShadowService shadow = Shadows.shadowOf(service);
        NotificationManager manager =
                (NotificationManager) service.getSystemService(Context.NOTIFICATION_SERVICE);
        assertNotNull(manager.getNotificationChannel(IDLE_CHANNEL));
        assertEquals(3, shadow.getLastForegroundNotificationId());
        assertTrue(shadow.isForegroundStopped());
        assertEquals(START_ID, shadow.getStopSelfId());
    }
}
