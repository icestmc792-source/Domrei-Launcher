package com.domrei.gameengine

import android.app.Activity
import android.app.GameManager
import android.app.GameState
import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.Window
import android.view.WindowManager
import kotlin.math.abs

/**
 * Lightweight descriptor of an Android [Display.Mode] for testable refresh-rate selection.
 */
data class DisplayModeSpec(
    val modeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRate: Float,
)

/**
 * Wrapper around Android 12+ ADPF [PerformanceHintManager.Session] for the game render thread.
 */
interface RenderHintSessionHandle : AutoCloseable {
    fun updateTargetRefreshRate(refreshRate: Float)
}

/**
 * Display, LTPO refresh-rate, cutout, freeform windowing, ADPF, and Game Mode helpers tuned for
 * Xiaomi HyperOS 3 (Android 16) and modern Android flagships/tablets/foldables.
 */
object HyperOsDisplayOptimizer {

    /**
     * Selects the best refresh mode at [activeMode]'s physical resolution. A positive
     * [targetFps] picks the mode closest to the renderer's cap (preferring the higher rate on a
     * tie) so a 60 FPS cap does not force the panel into 120/144 Hz and waste power/thermal
     * headroom. A non-positive target keeps the previous "highest refresh" behavior.
     */
    fun selectBestRefreshRateMode(
        modes: List<DisplayModeSpec>,
        activeMode: DisplayModeSpec?,
        targetFps: Int = 0,
    ): DisplayModeSpec? {
        if (modes.isEmpty()) return activeMode
        val sameResolutionModes = if (
            activeMode != null &&
            activeMode.physicalWidth > 0 &&
            activeMode.physicalHeight > 0
        ) {
            modes.filter {
                it.physicalWidth == activeMode.physicalWidth &&
                    it.physicalHeight == activeMode.physicalHeight
            }.ifEmpty { modes }
        } else {
            modes
        }

        val targetRefresh = targetFps.takeIf { it in 30..480 }
        val best = if (targetRefresh != null) {
            sameResolutionModes.minWithOrNull(
                compareBy<DisplayModeSpec> { abs(it.refreshRate - targetRefresh) }
                    .thenByDescending { it.refreshRate },
            )
        } else {
            sameResolutionModes.maxByOrNull { it.refreshRate }
        } ?: return activeMode
        if (activeMode != null &&
            activeMode in sameResolutionModes &&
            abs(best.refreshRate - activeMode.refreshRate) < 0.05f
        ) {
            return activeMode
        }
        return best
    }

    /**
     * Converts a target display refresh rate (Hz) into the ADPF target frame duration in nanoseconds.
     */
    fun computeTargetFrameDurationNanos(refreshRate: Float): Long {
        val safeHz = refreshRate.takeIf { it.isFinite() && it in 30f..480f } ?: 60f
        return (1_000_000_000.0 / safeHz).toLong().coerceAtLeast(1_000_000L)
    }

    /**
     * Selects the ADPF target work duration for the render thread: tracks display refresh cadence
     * when VSync-paced, or uses a tight high-throughput budget (300 FPS / 3.33 ms) when uncapped
     * so Android's PID governor keeps big cores and GPU boosted under unlimited FPS.
     */
    fun computeAdpfTargetDurationNanos(refreshRate: Float, surfaceVsync: Boolean): Long {
        return if (surfaceVsync) {
            computeTargetFrameDurationNanos(refreshRate)
        } else {
            3_333_333L
        }
    }

    /**
     * Computes scaled render buffer dimensions from container bounds while enforcing safe minimums.
     */
    fun computeScaledResolution(
        containerWidth: Int,
        containerHeight: Int,
        resolutionScale: Int,
        enforceLandscapeFloor: Boolean = false,
    ): Pair<Int, Int> {
        val safeScale = resolutionScale.coerceIn(25, 200)
        val baseW = if (enforceLandscapeFloor) {
            maxOf(containerWidth, containerHeight).coerceAtLeast(1280)
        } else {
            containerWidth.coerceAtLeast(320)
        }
        val baseH = if (enforceLandscapeFloor) {
            minOf(containerWidth, containerHeight).coerceAtLeast(720)
        } else {
            containerHeight.coerceAtLeast(180)
        }
        val scaledW = ((baseW * safeScale) / 100).coerceAtLeast(320)
        val scaledH = ((baseH * safeScale) / 100).coerceAtLeast(180)
        return scaledW to scaledH
    }

    /**
     * Returns true when running on Xiaomi / Redmi / POCO HyperOS or MIUI firmware.
     */
    fun isHyperOsOrMiui(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
        hyperOsVersion: String? = readSystemProperty("ro.mi.os.version.name"),
        miuiVersionName: String? = readSystemProperty("ro.miui.ui.version.name"),
    ): Boolean {
        if (!hyperOsVersion.isNullOrBlank() || !miuiVersionName.isNullOrBlank()) {
            return true
        }
        val vendor = "$manufacturer $brand".lowercase()
        return vendor.contains("xiaomi") ||
            vendor.contains("redmi") ||
            vendor.contains("poco") ||
            vendor.contains("blackshark")
    }

    fun readSystemProperty(key: String): String? {
        return runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getter = clazz.getMethod("get", String::class.java)
            (getter.invoke(null, key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    /**
     * Configures edge-to-edge rendering and punch-hole / notch cutout mode matching MojoLauncher's
     * `ignoreNotch` setting before `setContentView`.
     */
    @Suppress("DEPRECATION")
    fun configureCutoutAndEdgeToEdge(window: Window, ignoreNotch: Boolean = true) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = when {
                    !ignoreNotch -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun resolveActivityDisplay(activity: Activity): Display? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { activity.display }.getOrNull() ?: activity.windowManager?.defaultDisplay
        } else {
            activity.windowManager?.defaultDisplay
        }
    }

    /**
     * Resolves full physical bounds when fullscreen (including cutouts/nav bars) or active window
     * bounds when in HyperOS 3 floating window / split-screen multi-window mode.
     */
    @Suppress("DEPRECATION")
    fun resolveLaunchDisplayBounds(activity: Activity): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = runCatching {
                if (activity.isInMultiWindowMode) {
                    activity.windowManager.currentWindowMetrics
                } else {
                    activity.windowManager.maximumWindowMetrics
                }
            }.getOrNull()
            val bounds = metrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val realMetrics = DisplayMetrics()
        resolveActivityDisplay(activity)?.getRealMetrics(realMetrics)
        if (realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0) {
            return realMetrics.widthPixels to realMetrics.heightPixels
        }
        val fallback = activity.resources.displayMetrics
        return fallback.widthPixels to fallback.heightPixels
    }

    /**
     * Applies the window's highest-refresh-rate display mode using both `preferredDisplayModeId`
     * and `preferredRefreshRate` so HyperOS 3's RefreshRateService does not cap the app to 60 Hz.
     */
    @Suppress("DEPRECATION")
    fun applyPreferredRefreshRate(activity: Activity, targetFps: Int = 0): Float {
        val display = resolveActivityDisplay(activity) ?: return 60f
        var resolvedRefreshRate = display.refreshRate.takeIf { it > 0f } ?: 60f
        val activeRaw = display.mode
        val activeSpec = activeRaw?.let {
            DisplayModeSpec(
                modeId = it.modeId,
                physicalWidth = it.physicalWidth,
                physicalHeight = it.physicalHeight,
                refreshRate = it.refreshRate,
            )
        }
        val supportedSpecs = display.supportedModes.map {
            DisplayModeSpec(
                modeId = it.modeId,
                physicalWidth = it.physicalWidth,
                physicalHeight = it.physicalHeight,
                refreshRate = it.refreshRate,
            )
        }
        val bestMode = selectBestRefreshRateMode(supportedSpecs, activeSpec, targetFps)
        if (bestMode != null) {
            resolvedRefreshRate = bestMode.refreshRate
            val attrs = activity.window.attributes
            if (attrs.preferredDisplayModeId != bestMode.modeId ||
                attrs.preferredRefreshRate != bestMode.refreshRate
            ) {
                attrs.preferredDisplayModeId = bestMode.modeId
                attrs.preferredRefreshRate = bestMode.refreshRate
                activity.window.attributes = attrs
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                if (!activity.window.attributes.preferMinimalPostProcessing) {
                    activity.window.setPreferMinimalPostProcessing(true)
                }
            }
        }
        return resolvedRefreshRate
    }

    /**
     * Chooses the frame-rate hint handed to SurfaceFlinger: the smaller of the panel refresh rate
     * and the renderer's configured FPS cap, so SurfaceFlinger never targets a higher cadence than
     * the game can sustain. An unset/non-positive cap means "use the panel refresh".
     */
    fun computeSurfaceFrameRateHint(
        refreshRate: Float,
        surfaceVsync: Boolean,
        targetFps: Int = 0,
    ): Float {
        val refresh = refreshRate.takeIf { it.isFinite() && it >= 30f } ?: return 0f
        val cap = targetFps.takeIf { it in 30..480 }?.toFloat() ?: return refresh
        return cap.coerceAtMost(refresh)
    }

    /**
     * Configures SurfaceFlinger frame pacing: enforces [refreshRate] fixed-source cadence when
     * [surfaceVsync] is enabled, and advertises the renderer's real [targetFps] cap otherwise.
     * Uses `ONLY_IF_SEAMLESS` so repeated focus/resume/display callbacks do not trigger disruptive
     * display mode switches and the resulting frame drops.
     */
    fun applySurfaceFrameRate(
        surface: Surface,
        refreshRate: Float,
        surfaceVsync: Boolean,
        targetFps: Int = 0,
    ) {
        val targetHz = computeSurfaceFrameRateHint(refreshRate, surfaceVsync, targetFps)
        if (targetHz <= 0f) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val compatibility = if (surfaceVsync) {
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                } else {
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                }
                surface.setFrameRate(
                    targetHz,
                    compatibility,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                )
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                surface.setFrameRate(targetHz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
    }

    /**
     * Updates Android 13+ [GameManager] state so HyperOS 3 Game Turbo / system scheduler boosts
     * loading phases and stabilizes active gameplay frame pacing.
     */
    fun updateGameState(context: Context, isLoading: Boolean, uninterrupted: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val gameManager = context.getSystemService(GameManager::class.java) ?: return
                val mode = if (uninterrupted) {
                    GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE
                } else {
                    GameState.MODE_GAMEPLAY_INTERRUPTIBLE
                }
                gameManager.setGameState(GameState(isLoading, mode))
            }
        }
    }

    /**
     * Creates an ADPF [PerformanceHintManager.Session] bound to the Minecraft render thread TID so
     * HyperOS 3 EAS/CFS keeps the render thread on performance cores.
     */
    fun createRenderHintSession(
        context: Context,
        renderTid: Int,
        targetRefreshRate: Float,
    ): RenderHintSessionHandle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || renderTid <= 0) {
            return null
        }
        return runCatching {
            val hintManager = context.getSystemService(PerformanceHintManager::class.java)
                ?: return null
            val initialTargetNanos = computeTargetFrameDurationNanos(targetRefreshRate)
            val session = hintManager.createHintSession(intArrayOf(renderTid), initialTargetNanos)
                ?: return null
            object : RenderHintSessionHandle {
                override fun updateTargetRefreshRate(refreshRate: Float) {
                    runCatching {
                        session.updateTargetWorkDuration(computeTargetFrameDurationNanos(refreshRate))
                    }
                }

                override fun close() {
                    runCatching { session.close() }
                }
            }
        }.getOrNull()
    }
}
