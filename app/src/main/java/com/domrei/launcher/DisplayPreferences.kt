package com.domrei.launcher

import android.content.Context
import android.net.Uri
import com.domrei.gameengine.GameDisplayPreferencesStore
import com.domrei.gameengine.renderer.RendererManager
import com.domrei.gameengine.renderer.RendererPlugin
import com.domrei.gameengine.renderer.VulkanDriverInfo
import com.domrei.gameengine.renderer.VulkanDriverManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Persists MojoLauncher-aligned Video / Display and Renderer settings in SharedPreferences:
 * notch cutout override, resolution scaler, sustained performance, alternate surface rendering,
 * force VSync, ANGLE provider, and Vulkan driver selection.
 */
enum class DisplayScope { JAVA, HORIZON }

class DisplayPreferences(
    context: Context,
    private val scope: DisplayScope = DisplayScope.JAVA,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val sharedStore by lazy {
        GameDisplayPreferencesStore(appContext)
    }

    private fun key(name: String): String =
        if (scope == DisplayScope.HORIZON) "horizon_$name" else name

    fun loadResolutionScale(): Int {
        if (scope == DisplayScope.HORIZON) {
            return runCatching { prefs.getInt(key(KEY_RES_SCALE), DEFAULT_RES_SCALE) }
                .getOrDefault(DEFAULT_RES_SCALE)
                .coerceIn(HORIZON_MIN_RES_SCALE, 200)
        }
        val shared = sharedStore.loadResolutionScale()
        if (shared != null) {
            val currentPref = runCatching {
                prefs.getInt(KEY_RES_SCALE, DEFAULT_RES_SCALE)
            }.getOrDefault(DEFAULT_RES_SCALE)
            if (currentPref != shared) {
                prefs.edit().putInt(KEY_RES_SCALE, shared).apply()
            }
            return shared
        }
        val legacy = runCatching {
            prefs.getInt(KEY_RES_SCALE, DEFAULT_RES_SCALE)
        }.getOrDefault(DEFAULT_RES_SCALE).coerceIn(25, 200)
        if (prefs.contains(KEY_RES_SCALE)) {
            sharedStore.saveResolutionScale(legacy)
        }
        return legacy
    }

    fun saveResolutionScale(scale: Int) {
        if (scope == DisplayScope.HORIZON) {
            prefs.edit()
                .putInt(key(KEY_RES_SCALE), scale.coerceIn(HORIZON_MIN_RES_SCALE, 200))
                .apply()
            return
        }
        val clamped = scale.coerceIn(25, 200)
        prefs.edit()
            .putInt(KEY_RES_SCALE, clamped)
            .apply()
        sharedStore.saveResolutionScale(clamped)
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

    suspend fun importPluginUri(
        sourceUri: Uri,
        rendererManager: RendererManager,
    ): Result<RendererPlugin> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = appContext.contentResolver
            val displayName = resolver.queryDisplayName(sourceUri) ?: "renderer-plugin.apk"
            resolver.openInputStream(sourceUri)?.use { stream ->
                rendererManager.importPluginFromStream(stream, displayName).getOrThrow()
            } ?: throw IOException("Unable to open selected plugin file")
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun importVulkanDriverUri(
        sourceUri: Uri,
        vulkanDriverManager: VulkanDriverManager,
        scope: String = VulkanDriverManager.SCOPE_JAVA,
    ): Result<VulkanDriverInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = appContext.contentResolver
            val displayName = resolver.queryDisplayName(sourceUri) ?: "driver.zip"
            resolver.openInputStream(sourceUri)?.use { stream ->
                vulkanDriverManager.importDriverFromStream(stream, displayName).getOrThrow()
            } ?: throw IOException("Unable to open selected Vulkan driver zip")
        }.onFailure { if (it is CancellationException) throw it }
    }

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
