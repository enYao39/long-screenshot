package com.wellorbetter.longscreenshot

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore : Application(), XposedServiceHelper.OnServiceListener {
    private val prefs by lazy {
        createDeviceProtectedStorageContext().getSharedPreferences(ModuleOptions.GROUP, MODE_PRIVATE)
    }
    private val launcher by lazy {
        ComponentName(packageName, "${SettingsActivity::class.java.packageName}.LauncherActivity")
    }
    private var service: XposedService? = null
    private val synced = MutableStateFlow(false)
    val synchronizedWithLsposed = synced.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(this)
    }

    fun read(key: String) = prefs.getBoolean(key, key == ModuleOptions.COMPARE_FIXED_FRAMES)

    @Synchronized
    fun write(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
        synchronize()
    }

    fun launcherHidden(): Boolean =
        packageManager.getComponentEnabledSetting(launcher) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    fun setLauncherHidden(hidden: Boolean) {
        val state = if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        packageManager.setComponentEnabledSetting(launcher, state, PackageManager.DONT_KILL_APP)
    }

    @Synchronized
    fun requestScreenshotRestart(): Boolean = runCatching {
        service?.getRemotePreferences(ModuleOptions.GROUP)?.edit()
            ?.putString(ModuleOptions.RESTART_SCREENSHOT, UUID.randomUUID().toString())
            ?.commit() == true
    }.getOrDefault(false)

    fun requestSystemUiRestart(): Boolean = try {
        // pidof matches the main process name, excluding the :screenshot worker.
        val process = ProcessBuilder("su", "-c",
            "pids=\$(/system/bin/pidof com.android.systemui) && [ -n \"\$pids\" ] && kill -TERM \$pids")
            .redirectErrorStream(true)
            .redirectOutput(File("/dev/null"))
            .start()
        try {
            process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0
        } finally {
            process.destroy()
        }
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    @Synchronized
    override fun onServiceBind(service: XposedService) {
        this.service = service
        synchronize()
    }

    @Synchronized
    override fun onServiceDied(service: XposedService) {
        if (this.service === service) {
            this.service = null
            synced.value = false
        }
    }

    private fun synchronize() {
        synced.value = runCatching {
            service?.getRemotePreferences(ModuleOptions.GROUP)?.edit()
                ?.putBoolean(ModuleOptions.REPLACE, read(ModuleOptions.REPLACE))
                ?.putBoolean(ModuleOptions.KEEP_FIXED_BANDS, read(ModuleOptions.KEEP_FIXED_BANDS))
                ?.putBoolean(ModuleOptions.COMPARE_FIXED_FRAMES, read(ModuleOptions.COMPARE_FIXED_FRAMES))
                ?.putBoolean(ModuleOptions.DEBUG, read(ModuleOptions.DEBUG))
                ?.commit() == true
        }.getOrDefault(false)
    }
}
