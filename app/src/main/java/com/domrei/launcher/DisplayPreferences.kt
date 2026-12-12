package com.domrei.launcher

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

enum class DisplayScope { JAVA, HORIZON }

class DisplayPreferences(
    context: Context,
    private val scope: DisplayScope = DisplayScope.JAVA,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun key(name: String): String =
        if (scope == DisplayScope.HORIZON) "horizon_$name" else name

    fun loadResolutionScale(): Int {
        return runCatching { prefs.getInt(key(KEY_RES_SCALE), DEFAULT_RES_SCALE) }
            .getOrDefault(DEFAULT_RES_SCALE)
            .coerceIn(if (scope == DisplayScope.HORIZON) HORIZON_MIN_RES_SCALE else 25, 200)
    }

    fun saveResolutionScale(scale: Int) {
        val clamped = scale.coerceIn(if (scope == DisplayScope.HORIZON) HORIZON_MIN_RES_SCALE else 25, 200)
        prefs.edit()
            .putInt(key(KEY_RES_SCALE), clamped)
            .apply()
    }

    fun loadIgnoreNotch(): Boolean = loadBoolean(KEY_IGNORE_NOTCH, DEFAULT_IGNORE_NOTCH)

    fun saveIgnoreNotch(value: Boolean) = saveBoolean(KEY_IGNORE_NOTCH, value)

    fun loadUseAngle(): Boolean = loadBoolean(KEY_USE_ANGLE, DEFAULT_USE_ANGLE)

    fun saveUseAngle(value: Boolean) = saveBoolean(KEY_USE_ANGLE, value)

    fun loadUseSystemVulkanDriver(): Boolean = loadBoolean(KEY_SYSTEM_VULKAN, false)

    fun saveUseSystemVulkanDriver(value: Boolean) = saveBoolean(KEY_SYSTEM_VULKAN, value)

    fun loadUseSurfaceViewRendering(): Boolean = loadBoolean(KEY_SURFACE_VIEW, true)

    fun saveUseSurfaceViewRendering(value: Boolean) = saveBoolean(KEY_SURFACE_VIEW, value)

    fun loadSurfaceVsync(): Boolean = loadBoolean(KEY_SURFACE_VSYNC, DEFAULT_SURFACE_VSYNC)

    fun saveSurfaceVsync(value: Boolean) = saveBoolean(KEY_SURFACE_VSYNC, value)

    fun loadSustainedPerformanceMode(): Boolean = loadBoolean(KEY_SUSTAINED_PERF, DEFAULT_SUSTAINED_PERF)

    fun saveSustainedPerformanceMode(value: Boolean) = saveBoolean(KEY_SUSTAINED_PERF, value)

    private fun loadBoolean(key: String, defaultValue: Boolean): Boolean {
        return runCatching { prefs.getBoolean(this.key(key), defaultValue) }
            .getOrDefault(defaultValue)
    }

    private fun saveBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(this.key(key), value).apply()
    }

    companion object {
        private const val PREFS_NAME = "domrei_display_preferences"
        private const val KEY_RES_SCALE = "resolution_scale"
        private const val KEY_IGNORE_NOTCH = "ignore_notch"
        private const val KEY_USE_ANGLE = "use_angle"
        private const val KEY_SYSTEM_VULKAN = "use_system_vulkan_driver"
        private const val KEY_SURFACE_VIEW = "use_surface_view_rendering"
        private const val KEY_SURFACE_VSYNC = "surface_vsync"
        private const val KEY_SUSTAINED_PERF = "sustained_performance_mode"
        const val HORIZON_MIN_RES_SCALE = 50
        const val DEFAULT_RES_SCALE = 100
        const val DEFAULT_IGNORE_NOTCH = false
        const val DEFAULT_USE_ANGLE = false
        const val DEFAULT_SURFACE_VSYNC = false
        const val DEFAULT_SUSTAINED_PERF = false
    }
}
