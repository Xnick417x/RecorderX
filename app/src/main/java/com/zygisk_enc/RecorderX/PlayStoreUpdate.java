package com.zygisk_enc.RecorderX;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.util.Log;
import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.install.model.UpdateAvailability;
import java.io.File;

final class PlayStoreUpdate {
    private static final String TAG = "RecorderX_Update";
    private static final String STORE_APP = "com.android.vending";
    private static final String STORE_PAGE =
            "https://play.google.com/store/apps/details?id=com.zygisk_enc.RecorderX.xnick";
    private static final String PREVIEW_FILE = "show-update-banner";

    private PlayStoreUpdate() {}

    static void whenAvailable(Context context, Runnable action) {
        if (isPreviewed(context)) {
            action.run();
            return;
        }
        AppUpdateManagerFactory.create(context.getApplicationContext())
                .getAppUpdateInfo()
                .addOnSuccessListener(info -> {
                    if (isNewer(info)) {
                        action.run();
                    }
                })
                .addOnFailureListener(e -> Log.i(TAG, "Google Play has no answer: " + e.getMessage()));
    }

    static void openStorePage(Context context) {
        Intent page = new Intent(Intent.ACTION_VIEW, Uri.parse(STORE_PAGE));
        try {
            context.startActivity(new Intent(page).setPackage(STORE_APP));
        } catch (ActivityNotFoundException e) {
            openInBrowser(context, page);
        }
    }

    private static void openInBrowser(Context context, Intent page) {
        try {
            context.startActivity(page);
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "No app can open the store page");
        }
    }

    private static boolean isNewer(AppUpdateInfo info) {
        return info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE;
    }

    // Debug builds are not on Google Play, so this file in the app's folder shows the banner
    static boolean isPreviewed(Context context) {
        boolean debuggable = (context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        return debuggable && new File(context.getFilesDir(), PREVIEW_FILE).exists();
    }
}
