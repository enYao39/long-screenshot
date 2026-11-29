package com.wellorbetter.longscreenshot;

import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

public final class ScrollScreenshotModule extends XposedModule {
    static final String TAG = "LunarisScrollScreenshot";
    static final String SYSTEM_UI = "com.android.systemui";
    static final String SCREENSHOT = SYSTEM_UI + ".screenshot.";
    static final String SCREENSHOT_PROCESS = SYSTEM_UI + ":screenshot";

    private final AtomicBoolean initialized = new AtomicBoolean();
    private String processName;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!SYSTEM_UI.equals(param.getPackageName())
                || !SCREENSHOT_PROCESS.equals(processName)
                || !initialized.compareAndSet(false, true)) return;

        ModuleOptions.connect(this);

        try {
            new OptimizedSystemUi(this, param.getClassLoader()).install();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            ModuleOptions.issue("This SystemUI does not expose the required screenshot interfaces", error);
        }
    }

}
