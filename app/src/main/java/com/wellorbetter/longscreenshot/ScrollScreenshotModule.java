package com.wellorbetter.longscreenshot;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.github.libxposed.api.XposedModule;

public final class ScrollScreenshotModule extends XposedModule {
    static final String TAG = "LunarisScrollScreenshot";
    static final String SYSTEM_UI = "com.android.systemui";
    static final String SCREENSHOT = SYSTEM_UI + ".screenshot.";
    private static final String SCREENSHOT_PROCESS = SYSTEM_UI + ":screenshot";

    private final AtomicBoolean initialized = new AtomicBoolean();
    private String processName;
    private SharedPreferences.OnSharedPreferenceChangeListener restartListener;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!SYSTEM_UI.equals(param.getPackageName())
                || !SCREENSHOT_PROCESS.equals(processName)
                || !initialized.compareAndSet(false, true)) return;

        SharedPreferences preferences = ModuleOptions.connect(this);
        if (preferences != null) registerProcessRestart(preferences);

        try {
            new OptimizedSystemUi(this, param.getClassLoader()).install();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            ModuleOptions.issue("This SystemUI does not expose the required screenshot interfaces", error);
        }
    }

    private void registerProcessRestart(SharedPreferences prefs) {
        try {
            AtomicReference<String> last = new AtomicReference<>(
                    prefs.getString(ModuleOptions.RESTART_SCREENSHOT, null));
            Handler main = new Handler(Looper.getMainLooper());
            restartListener = (changed, key) -> {
                if (key != null && !ModuleOptions.RESTART_SCREENSHOT.equals(key)) return;
                String request = changed.getString(ModuleOptions.RESTART_SCREENSHOT, null);
                if (request == null || request.equals(last.getAndSet(request))) return;
                main.post(() -> {
                    Log.i(TAG, "Restart requested for " + processName);
                    Process.killProcess(Process.myPid());
                });
            };
            prefs.registerOnSharedPreferenceChangeListener(restartListener);
            restartListener.onSharedPreferenceChanged(prefs, ModuleOptions.RESTART_SCREENSHOT);
        } catch (RuntimeException error) {
            ModuleOptions.issue("Could not listen for screenshot service restart requests", error);
        }
    }
}
