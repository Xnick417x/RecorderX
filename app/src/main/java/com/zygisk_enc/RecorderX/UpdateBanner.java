package com.zygisk_enc.RecorderX;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityManager;
import java.util.concurrent.TimeUnit;

final class UpdateBanner {
    private static final long ASK_INTERVAL_MS = TimeUnit.HOURS.toMillis(24);
    private static final int SHOWN_MS = 5000;
    private static final String PREFS_NAME = "update_prefs";
    private static final String KEY_LAST_ASK = "last_ask_ms";

    private final Activity activity;
    private final Runnable onChanged;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean shown = false;

    UpdateBanner(Activity activity, Runnable onChanged) {
        this.activity = activity;
        this.onChanged = onChanged;
    }

    boolean isShown() {
        return shown;
    }

    void askWhenDue() {
        SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!isDue(prefs.getLong(KEY_LAST_ASK, 0L), now) && !PlayStoreUpdate.isPreviewed(activity)) {
            return;
        }
        prefs.edit().putLong(KEY_LAST_ASK, now).apply();
        PlayStoreUpdate.whenAvailable(activity, this::show);
    }

    static boolean isDue(long lastAskMs, long nowMs) {
        return nowMs < lastAskMs || nowMs - lastAskMs >= ASK_INTERVAL_MS;
    }

    void openStore() {
        hide();
        PlayStoreUpdate.openStorePage(activity);
    }

    void hide() {
        cancelTimer();
        shown = false;
        onChanged.run();
    }

    void cancelTimer() {
        handler.removeCallbacksAndMessages(null);
    }

    private void show() {
        if (activity.isDestroyed() || !MainActivity.isActivityVisible()) {
            return;
        }
        shown = true;
        onChanged.run();
        handler.postDelayed(this::hide, shownMs());
    }

    private int shownMs() {
        AccessibilityManager accessibility = activity.getSystemService(AccessibilityManager.class);
        int content = AccessibilityManager.FLAG_CONTENT_TEXT | AccessibilityManager.FLAG_CONTENT_CONTROLS;
        return accessibility.getRecommendedTimeoutMillis(SHOWN_MS, content);
    }
}
