package com.zygisk_enc.RecorderX;

import java.util.concurrent.TimeUnit;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UpdateBannerTest {
    private static final long NOW_MS = TimeUnit.DAYS.toMillis(20000);

    @Test
    public void asksOnFirstOpenAndAgainAfterADay() {
        assertTrue(UpdateBanner.isDue(0L, NOW_MS));
        assertTrue(UpdateBanner.isDue(NOW_MS - TimeUnit.HOURS.toMillis(24), NOW_MS));
    }

    @Test
    public void staysQuietWithinADay() {
        assertFalse(UpdateBanner.isDue(NOW_MS, NOW_MS));
        assertFalse(UpdateBanner.isDue(NOW_MS - TimeUnit.HOURS.toMillis(23), NOW_MS));
    }

    @Test
    public void asksAgainWhenTheClockWasMovedBack() {
        assertTrue(UpdateBanner.isDue(NOW_MS + TimeUnit.HOURS.toMillis(1), NOW_MS));
    }
}
