package com.wellorbetter.longscreenshot;

import android.content.SharedPreferences;
import android.util.Log;

final class ModuleOptions {
    static final String GROUP = "screenshot_settings";
    static final String REPLACE = "replace_native_button";
    static final String KEEP_FIXED_BANDS = "keep_fixed_screenshot_bands";
    static final String COMPARE_FIXED_FRAMES = "compare_fixed_frames";
    static final String DEBUG = "debug_logging";
    static final String RESTART_SCREENSHOT = "restart_screenshot_worker";
    private static volatile SharedPreferences remote;

    static SharedPreferences connect(ScrollScreenshotModule module) {
        try {
            remote = module.getRemotePreferences(GROUP);
        } catch (RuntimeException e) {
            Log.i(ScrollScreenshotModule.TAG, "Module settings unavailable. Using defaults.");
        }
        return remote;
    }

    static boolean replaceNative() {
        return enabled(REPLACE);
    }

    static boolean keepFixedBands() {
        return enabled(KEEP_FIXED_BANDS);
    }

    static boolean compareFixedFrames() {
        SharedPreferences prefs = remote;
        return prefs == null || prefs.getBoolean(COMPARE_FIXED_FRAMES, true);
    }

    private static boolean enabled(String key) {
        SharedPreferences prefs = remote;
        return prefs != null && prefs.getBoolean(key, false);
    }

    static void debug(String message) {
        if (enabled(DEBUG)) Log.d(ScrollScreenshotModule.TAG, message);
    }

    static void issue(String message, Throwable error) {
        if (enabled(DEBUG)) Log.w(ScrollScreenshotModule.TAG, message, error);
        else Log.i(ScrollScreenshotModule.TAG, message);
    }

    private ModuleOptions() {}
}
