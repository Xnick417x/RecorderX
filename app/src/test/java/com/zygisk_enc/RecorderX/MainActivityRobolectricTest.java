package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MainActivityRobolectricTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        clearAllPrefs();
        RecorderService.resetForTesting();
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
    public void mainActivityHostsRustUiViewAndTracksVisibility() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        assertTrue(MainActivity.isActivityVisible());

        ViewGroup content = activity.findViewById(android.R.id.content);
        assertNotNull(content);
        assertTrue(content.getChildCount() > 0);
        View child = content.getChildAt(0);
        assertTrue(child instanceof RustUiView);

        controller.pause().stop().destroy();
        assertFalse(MainActivity.isActivityVisible());
    }

    @Test
    public void glassStyleHelperTracksUnifiedUiThemes() {
        assertEquals(GlassStyleHelper.UI_THEME_AMOLED, GlassStyleHelper.getUiTheme(context));
        assertFalse(GlassStyleHelper.isFrostFlavor(context));

        GlassStyleHelper.setUiTheme(context, GlassStyleHelper.UI_THEME_FROST);
        assertEquals(GlassStyleHelper.UI_THEME_FROST, GlassStyleHelper.getUiTheme(context));
        assertTrue(GlassStyleHelper.isFrostFlavor(context));

        GlassStyleHelper.setUiTheme(context, GlassStyleHelper.UI_THEME_SLATE);
        assertEquals(GlassStyleHelper.UI_THEME_SLATE, GlassStyleHelper.getUiTheme(context));
        assertFalse(GlassStyleHelper.isFrostFlavor(context));
    }
}
