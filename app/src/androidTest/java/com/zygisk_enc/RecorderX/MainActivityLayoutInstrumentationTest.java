package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.view.View;
import android.view.ViewGroup;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class MainActivityLayoutInstrumentationTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        clearAllPrefs();
    }

    @After
    public void tearDown() {
        MainActivity.finishIfOpen();
        RecorderService.resetForTesting();
        clearAllPrefs();
    }

    private void clearAllPrefs() {
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void rustUiHostMountsAndSurvivesOrientationChange() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                ViewGroup content = activity.findViewById(android.R.id.content);
                assertNotNull(content);
                assertTrue(content.getChildAt(0) instanceof RustUiView);
                activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            });
            scenario.onActivity(activity -> {
                ViewGroup content = activity.findViewById(android.R.id.content);
                assertNotNull(content);
                assertTrue(content.getChildAt(0) instanceof RustUiView);
            });
        }
    }

    @Test
    public void rtlLocaleAppliesCleanly() {
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString(LocaleManager.PREF_SELECTED_LANG, "ar")
                .commit();

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View decor = activity.getWindow().getDecorView();
                assertNotNull(decor);
                assertEquals(View.LAYOUT_DIRECTION_RTL,
                        activity.getResources().getConfiguration().getLayoutDirection());
            });
        }
    }
}
