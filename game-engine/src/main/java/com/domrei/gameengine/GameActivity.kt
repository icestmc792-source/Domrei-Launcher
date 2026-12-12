package com.domrei.gameengine

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.domrei.gameengine.controls.GameControlOverlayView
import com.domrei.gameengine.controls.GameControlsStore
import com.domrei.gameengine.runtime.DomreiJliRunner
import com.domrei.gameengine.runtime.DomreiJvmService
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Full-screen Android Activity running in the `:jvm` process that hosts the native
 * Minecraft `SurfaceView` (`ANativeWindow*`) and launches OpenJDK via [DomreiJliRunner].
 */
class GameActivity : Activity(), SurfaceHolder.Callback {

    private var gameSurfaceView: SurfaceView? = null
    private var gameTextureView: TextureView? = null
    private var textureSurface: Surface? = null

    /** The view currently hosting the game's rendering surface. */
    private val surfaceHostView: View?
        get() = gameSurfaceView ?: gameTextureView

    private lateinit var rootLayout: FrameLayout
    private lateinit var surfaceContainer: FrameLayout
    private lateinit var overlayRootContainer: FrameLayout
    private lateinit var controlsOverlayView: GameControlOverlayView
    private lateinit var controlsStore: GameControlsStore
    private lateinit var sidebarOverlay: GameSidebarOverlay
    private lateinit var fpsBadgeView: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var specFile: File? = null
    private var logFile: File? = null
    private var initialLaunchSpec: MinecraftLaunchSpec? = null

    @Volatile
    private var jvmStarted = false

    @Volatile
    private var activeNativeWindowPtr: Long = 0L

    @Volatile
    private var logPollingActive = false

    private var autoHiddenLogsOnGlCreated = false
    private var fpsDisplayEnabled = false
    private var controlsHidden = false
    private var fpsMeasuringActive = false
    private var fpsWindowStartNanos = 0L
    private var fpsFrameCount = 0
    private var lastObservedSwapCount = 0L
    private var lastDisplayedFps = -1
    private var fpsPollRunnable: Runnable? = null
    private var inputMmap: MappedByteBuffer? = null
    private val inputLock = Any()
    private var backInvokedCallback: Any? = null

    private var surfaceActivePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var virtualLookX = 960f
    private var virtualLookY = 540f
    private var resolutionScale: Int = 100
    private var surfaceVsync: Boolean = false
    private var targetFps: Int = 260
    private var targetResolutionWidth: Int = 0
    private var targetResolutionHeight: Int = 0
    private var currentSurfaceWidth: Int = 0
    private var currentSurfaceHeight: Int = 0
    private lateinit var displayPrefsStore: GameDisplayPreferencesStore
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var ignoreNotch: Boolean = false
    private var activeMaxRefreshRate: Float = 0f
    private var lastFrameRateSurface: Surface? = null
    private var lastFrameRateHz: Float = -1f
    private var lastFrameRateVsync: Boolean = false
    private var lastFrameRateTargetFps: Int = -1
    private var displayListener: DisplayManager.DisplayListener? = null
    private var renderHintSession: RenderHintSessionHandle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableActivityWindowTransitions()
        registerBackAsEscapeHandler()
        requestWindowFeature(Window.FEATURE_NO_TITLE)

        val specPath = intent?.getStringExtra(DomreiJvmService.EXTRA_SPEC_FILE_PATH)
        val logPath = intent?.getStringExtra(DomreiJvmService.EXTRA_LOG_FILE_PATH)
        if (specPath.isNullOrBlank() || logPath.isNullOrBlank()) {
            finish()
            return
        }
        specFile = File(specPath)
        logFile = File(logPath)
        initInputBridgeBuffer()

        // Read launch spec early to obtain configured resolution scaling and cutout mode
        val earlySpec = runCatching {
            DomreiJvmService.deserializeLaunchSpec(JSONObject(specFile!!.readText()))
        }.getOrNull()
        initialLaunchSpec = earlySpec
        displayPrefsStore = GameDisplayPreferencesStore(this)
        val specScale = (earlySpec?.resolutionScale ?: 100).coerceIn(25, 200)
        val persistedScale = displayPrefsStore.loadResolutionScale()
        resolutionScale = persistedScale ?: specScale
        if (persistedScale == null) {
            displayPrefsStore.saveResolutionScale(resolutionScale)
        }
        surfaceVsync = earlySpec?.surfaceVsync ?: false
        targetFps = earlySpec?.targetFps ?: 260
        if (earlySpec != null && resolutionScale == specScale && earlySpec.windowWidth > 0 && earlySpec.windowHeight > 0) {
            targetResolutionWidth = earlySpec.windowWidth
            targetResolutionHeight = earlySpec.windowHeight
        } else {
            val dm = resources.displayMetrics
            val (scaledW, scaledH) = HyperOsDisplayOptimizer.computeScaledResolution(
                containerWidth = dm.widthPixels,
                containerHeight = dm.heightPixels,
                resolutionScale = resolutionScale,
                enforceLandscapeFloor = !isInMultiWindowMode,
            )
            targetResolutionWidth = scaledW
            targetResolutionHeight = scaledH
        }
        ignoreNotch = earlySpec?.ignoreNotch ?: false

        // Keep the Activity window edge-to-edge full screen (like ControlLayoutEditorActivity) so the
        // sidebar overlay always reaches every physical screen edge; honor !ignoreNotch on surfaceContainer.
        HyperOsDisplayOptimizer.configureCutoutAndEdgeToEdge(window, ignoreNotch = true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        applyMaxRefreshRate()
        HyperOsDisplayOptimizer.updateGameState(this, isLoading = true, uninterrupted = false)
        if (earlySpec?.sustainedPerformanceMode == true) {
            runCatching { window.setSustainedPerformanceMode(true) }
        }

        rootLayout = FrameLayout(this).apply {
            isMotionEventSplittingEnabled = true
            if (earlySpec?.useSurfaceViewRendering == false || !ignoreNotch) {
                setBackgroundColor(Color.BLACK)
            }
        }
        surfaceContainer = FrameLayout(this).apply {
            isMotionEventSplittingEnabled = true
        }
        rootLayout.addView(
            surfaceContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        // 1. Game surface. SurfaceView (ZalithLauncher2-style) is the default and gives the
        //    renderer its own window; TextureView can be selected in Display and Renderer.
        val surfaceParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
        val surfaceTouchListener = View.OnTouchListener { _, event ->
            handleSurfaceTouchEvent(event)
            true
        }
        if (earlySpec?.useSurfaceViewRendering != false) {
            // Avoid full-screen window background overdraw underneath hardware SurfaceView
            window.setBackgroundDrawable(null)
            gameSurfaceView = SurfaceView(this).apply {
                setZOrderOnTop(false)
                setZOrderMediaOverlay(false)
                // Opaque RGBX_8888 matches native bridge ANativeWindow geometry and skips GPU alpha blending.
                holder.setFormat(PixelFormat.RGBX_8888)
                if (targetResolutionWidth > 0 && targetResolutionHeight > 0) {
                    holder.setFixedSize(targetResolutionWidth, targetResolutionHeight)
                }
                holder.addCallback(this@GameActivity)
                isFocusable = true
                isFocusableInTouchMode = true
                setOnTouchListener(surfaceTouchListener)
            }
            surfaceContainer.addView(gameSurfaceView, surfaceParams)
        } else {
            gameTextureView = TextureView(this).apply {
                isOpaque = true
                isFocusable = true
                isFocusableInTouchMode = true
                setOnTouchListener(surfaceTouchListener)
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        texture: SurfaceTexture, width: Int, height: Int,
                    ) {
                        if (targetResolutionWidth > 0 && targetResolutionHeight > 0) {
                            texture.setDefaultBufferSize(
                                targetResolutionWidth, targetResolutionHeight
                            )
                        }
                        val surface = Surface(texture)
                        textureSurface = surface
                        onGameSurfaceReady(surface, width, height)
                    }

                    override fun onSurfaceTextureSizeChanged(
                        texture: SurfaceTexture, width: Int, height: Int,
                    ) = onGameSurfaceSizeChanged(width, height)

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        onGameSurfaceDestroyed()
                        textureSurface?.release()
                        textureSurface = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                        if (fpsDisplayEnabled && fpsMeasuringActive) {
                            recordFpsFrameTick(System.nanoTime())
                        }
                    }
                }
            }
            surfaceContainer.addView(gameTextureView, surfaceParams)
        }

        overlayRootContainer = FrameLayout(this).apply {
            isMotionEventSplittingEnabled = true
            // Keep overlay above TextureView/SurfaceView without triggering empty shadow layers.
            outlineProvider = null
            translationZ = dp(12).toFloat()
        }
        rootLayout.addView(
            overlayRootContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        )
        overlayRootContainer.bringToFront()

        val overlayPrefs = getSharedPreferences(PREFS_GAME_OVERLAY, MODE_PRIVATE)
        val appearancePrefs = getSharedPreferences(PREFS_APPEARANCE, MODE_PRIVATE)
        val accentColor = appearancePrefs.getInt(KEY_ACCENT_ARGB, DEFAULT_ACCENT_ARGB)
        fpsDisplayEnabled = overlayPrefs.getBoolean(KEY_FPS_DISPLAY_ENABLED, false)
        controlsHidden = overlayPrefs.getBoolean(KEY_CONTROLS_HIDDEN, false)
        val savedEdgeName = overlayPrefs.getString(KEY_SIDEBAR_EDGE, GameSidebarEdge.LEFT.name)
        val initialEdge = GameSidebarEdge.entries.firstOrNull { it.name == savedEdgeName }
            ?: GameSidebarEdge.LEFT
        val initialFraction = overlayPrefs.getFloat(KEY_SIDEBAR_FRACTION, 0.5f)

        controlsStore = GameControlsStore(this)
        val initialControlsIndex = controlsStore.loadIndex(this)
        val initialControlDoc = controlsStore.loadDocument(initialControlsIndex.selectedLayoutId)

        controlsOverlayView = GameControlOverlayView(
            context = this,
            accentColor = accentColor,
            onGlfwKeyEvent = { glfwKeyCode, pressed ->
                writeInputEvent(
                    type = 3,
                    p1 = glfwKeyCode,
                    p2 = 0,
                    p3 = if (pressed) 1 else 0,
                    f1 = 0f,
                    f2 = 0f,
                )
            },
            onGlfwMouseButton = { buttonIndex, pressed ->
                writeInputEvent(
                    type = 2,
                    p1 = buttonIndex,
                    p2 = if (pressed) 1 else 0,
                    p3 = 0,
                    f1 = virtualLookX,
                    f2 = virtualLookY,
                )
            },
            onCameraLookDelta = { dx, dy ->
                handleOverlayCameraLookDelta(dx, dy)
            },
        ).apply {
            setLayoutDocument(initialControlDoc)
            setControlsHidden(controlsHidden)
        }
        overlayRootContainer.addView(
            controlsOverlayView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        fpsBadgeView = TextView(this).apply {
            text = getString(R.string.game_fps_badge_format, 0)
            setTextColor(Color.rgb(126, 226, 168))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            minWidth = dp(78)
            background = GradientDrawable().apply {
                setColor(Color.argb(179, 31, 31, 31))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), Color.argb(72, 255, 255, 255))
            }
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = if (fpsDisplayEnabled) View.VISIBLE else View.GONE
        }
        overlayRootContainer.addView(
            fpsBadgeView,
            FrameLayout.LayoutParams(
                dp(86),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                setMargins(dp(14), dp(12), dp(14), dp(12))
            },
        )

        sidebarOverlay = GameSidebarOverlay(
            context = this,
            accentColor = accentColor,
            initialEdge = initialEdge,
            initialEdgeFraction = initialFraction,
            initialResolutionScale = resolutionScale,
            initialFpsEnabled = fpsDisplayEnabled,
            initialControlsHidden = controlsHidden,
            initialControlLayouts = initialControlsIndex.layouts,
            initialSelectedControlLayoutId = initialControlsIndex.selectedLayoutId,
            resolveResolutionPreview = { previewScale ->
                val containerW = surfaceContainer.width.takeIf { it > 0 }
                    ?: resources.displayMetrics.widthPixels
                val containerH = surfaceContainer.height.takeIf { it > 0 }
                    ?: resources.displayMetrics.heightPixels
                HyperOsDisplayOptimizer.computeScaledResolution(
                    containerWidth = containerW,
                    containerHeight = containerH,
                    resolutionScale = previewScale,
                    enforceLandscapeFloor = !isInMultiWindowMode,
                )
            },
            onEdgeCommitted = { nextEdge, nextFrac ->
                overlayPrefs.edit()
                    .putString(KEY_SIDEBAR_EDGE, nextEdge.name)
                    .putFloat(KEY_SIDEBAR_FRACTION, nextFrac)
                    .apply()
            },
            onResolutionScaleCommitted = { nextScale ->
                val clamped = GameSidebarMath.clampResolutionScale(nextScale)
                if (resolutionScale != clamped) {
                    resolutionScale = clamped
                    val w = surfaceContainer.width
                    val h = surfaceContainer.height
                    if (w > 0 && h > 0) {
                        reconcileScaledSurfaceSize(w, h)
                    }
                    ioExecutor.execute { displayPrefsStore.saveResolutionScale(clamped) }
                }
            },
            onFpsDisplayChanged = { enabled ->
                fpsDisplayEnabled = enabled
                overlayPrefs.edit().putBoolean(KEY_FPS_DISPLAY_ENABLED, enabled).apply()
                setFpsOverlayEnabled(enabled)
            },
            onControlsHiddenChanged = { hidden ->
                controlsHidden = hidden
                overlayPrefs.edit().putBoolean(KEY_CONTROLS_HIDDEN, hidden).apply()
                if (::controlsOverlayView.isInitialized) {
                    controlsOverlayView.setControlsHidden(hidden)
                }
            },
            onControlLayoutSelected = { selected ->
                val updated = controlsStore.selectLayout(selected.id, this)
                if (::controlsOverlayView.isInitialized) {
                    controlsOverlayView.setLayoutDocument(
                        controlsStore.loadDocument(updated.selectedLayoutId),
                    )
                }
            },
        )
        overlayRootContainer.addView(
            sidebarOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        sidebarOverlay.outlineProvider = null
        sidebarOverlay.translationZ = dp(8).toFloat()
        sidebarOverlay.bringToFront()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            surfaceContainer.setOnApplyWindowInsetsListener { view, insets ->
                val cutout = if (!ignoreNotch) insets.displayCutout else null
                val l = cutout?.safeInsetLeft ?: 0
                val t = cutout?.safeInsetTop ?: 0
                val r = cutout?.safeInsetRight ?: 0
                val b = cutout?.safeInsetBottom ?: 0
                if (view.paddingLeft != l || view.paddingTop != t || view.paddingRight != r || view.paddingBottom != b) {
                    view.setPadding(l, t, r, b)
                }
                insets
            }
            overlayRootContainer.setOnApplyWindowInsetsListener { _, insets ->
                val cutout = insets.displayCutout
                val targetLeft = dp(14) + (cutout?.safeInsetLeft ?: 0)
                val targetTop = dp(12) + (cutout?.safeInsetTop ?: 0)
                val badgeLp = fpsBadgeView.layoutParams as FrameLayout.LayoutParams
                if (badgeLp.leftMargin != targetLeft || badgeLp.topMargin != targetTop) {
                    badgeLp.leftMargin = targetLeft
                    badgeLp.topMargin = targetTop
                    fpsBadgeView.layoutParams = badgeLp
                }
                insets
            }
        }
        surfaceContainer.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val newW = right - left
            val newH = bottom - top
            val oldW = oldRight - oldLeft
            val oldH = oldBottom - oldTop
            if (newW > 0 && newH > 0 && (newW != oldW || newH != oldH)) {
                reconcileScaledSurfaceSize(newW, newH)
                if (::sidebarOverlay.isInitialized) {
                    sidebarOverlay.updateResolutionReadout()
                }
            }
        }

        setContentView(rootLayout)
        enableSplitTouchOnWindowHierarchy()
        enableImmersiveFullscreen()
        registerDisplayListener()
        startLogTailer()
        setFpsOverlayEnabled(fpsDisplayEnabled)
    }

    override fun onResume() {
        super.onResume()
        applyMaxRefreshRate()
        applyActiveSurfaceFrameRate()
        enableImmersiveFullscreen()
        if (fpsDisplayEnabled) {
            startFpsMeasurement()
        }
        if (::displayPrefsStore.isInitialized && ::sidebarOverlay.isInitialized) {
            val syncedScale = displayPrefsStore.loadResolutionScale()
            if (syncedScale != null && syncedScale != resolutionScale) {
                resolutionScale = syncedScale
                sidebarOverlay.updateResolutionScale(resolutionScale)
                val w = surfaceContainer.width
                val h = surfaceContainer.height
                if (w > 0 && h > 0) {
                    reconcileScaledSurfaceSize(w, h)
                }
            }
        }
        if (::controlsStore.isInitialized && ::controlsOverlayView.isInitialized && ::sidebarOverlay.isInitialized) {
            val refreshedIndex = controlsStore.loadIndex(this)
            sidebarOverlay.updateControlLayouts(refreshedIndex.layouts, refreshedIndex.selectedLayoutId)
            controlsOverlayView.setLayoutDocument(controlsStore.loadDocument(refreshedIndex.selectedLayoutId))
        }
        if (autoHiddenLogsOnGlCreated) {
            HyperOsDisplayOptimizer.updateGameState(this, isLoading = false, uninterrupted = true)
        }
    }

    override fun onPause() {
        stopFpsMeasurement()
        if (::controlsOverlayView.isInitialized) {
            controlsOverlayView.releaseAllActiveInputs()
        }
        if (jvmStarted) {
            HyperOsDisplayOptimizer.updateGameState(this, isLoading = false, uninterrupted = false)
        }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyMaxRefreshRate()
            applyActiveSurfaceFrameRate()
            enableImmersiveFullscreen()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyMaxRefreshRate()
        applyActiveSurfaceFrameRate()
        enableImmersiveFullscreen()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {
        super.onMultiWindowModeChanged(isInMultiWindowMode)
        enableImmersiveFullscreen()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        onGameSurfaceReady(holder.surface, surfaceHostView?.width ?: 0, surfaceHostView?.height ?: 0)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        onGameSurfaceSizeChanged(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        onGameSurfaceDestroyed()
    }

    /** Shared surface-ready path for both SurfaceView and TextureView. */
    private fun onGameSurfaceReady(surface: Surface, width: Int, height: Int) {
        applySurfaceFrameRateIfChanged(surface)
        val winPtr = DomreiJliRunner.acquireNativeWindowPointer(surface)
        activeNativeWindowPtr = winPtr

        val containerW = surfaceContainer.width.takeIf { it > 0 }
            ?: width.takeIf { it > 0 }
            ?: surfaceHostView?.width
            ?: 0
        val containerH = surfaceContainer.height.takeIf { it > 0 }
            ?: height.takeIf { it > 0 }
            ?: surfaceHostView?.height
            ?: 0
        if (containerW > 0 && containerH > 0) {
            // Re-apply scaled holder/texture size on every surface creation (including app resume)
            // so returning from background never resets the buffer back to 100%.
            reconcileScaledSurfaceSize(containerW, containerH)
        }

        if (jvmStarted) return
        jvmStarted = true
        val viewW = width.takeIf { it > 0 } ?: surfaceHostView?.width ?: 0
        val viewH = height.takeIf { it > 0 } ?: surfaceHostView?.height ?: 0
        val surfaceW = when {
            targetResolutionWidth > 0 -> targetResolutionWidth
            currentSurfaceWidth > 0 -> currentSurfaceWidth
            viewW > 0 -> viewW
            else -> 1920
        }
        val surfaceH = when {
            targetResolutionHeight > 0 -> targetResolutionHeight
            currentSurfaceHeight > 0 -> currentSurfaceHeight
            viewH > 0 -> viewH
            else -> 1080
        }
        publishWindowResolution(surfaceW, surfaceH)
        startMinecraftJvmThread(winPtr, surfaceW, surfaceH)
    }

    private fun onGameSurfaceSizeChanged(width: Int, height: Int) {
        val containerW = surfaceContainer.width.takeIf { it > 0 } ?: width
        val containerH = surfaceContainer.height.takeIf { it > 0 } ?: height
        if (containerW > 0 && containerH > 0) {
            reconcileScaledSurfaceSize(
                containerWidth = containerW,
                containerHeight = containerH,
                reportedSurfaceWidth = width,
                reportedSurfaceHeight = height,
            )
        }
    }

    private fun publishWindowResolution(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val changed = currentSurfaceWidth != width || currentSurfaceHeight != height
        if (changed) {
            currentSurfaceWidth = width
            currentSurfaceHeight = height
            System.setProperty("glfwstub.windowWidth", width.toString())
            System.setProperty("glfwstub.windowHeight", height.toString())
            System.setProperty("domrei.window.width", width.toString())
            System.setProperty("domrei.window.height", height.toString())
        }
        val buf = inputMmap ?: return
        synchronized(inputLock) {
            try {
                // Header offsets [12..16] drive both GLFW (domreiPollInput) and SDL (getWindowWidth/Height)
                // cleanly on the next poll without triggering a duplicate type==6 framebuffer rebuild.
                if (buf.getInt(12) != width || buf.getInt(16) != height) {
                    buf.putInt(12, width)
                    buf.putInt(16, height)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun reconcileScaledSurfaceSize(
        containerWidth: Int,
        containerHeight: Int,
        reportedSurfaceWidth: Int = 0,
        reportedSurfaceHeight: Int = 0,
    ) {
        if (containerWidth <= 0 || containerHeight <= 0) return
        val inMultiWindow = isInMultiWindowMode
        val (scaledW, scaledH) = HyperOsDisplayOptimizer.computeScaledResolution(
            containerWidth = containerWidth,
            containerHeight = containerHeight,
            resolutionScale = resolutionScale,
            enforceLandscapeFloor = !inMultiWindow,
        )
        val targetChanged = scaledW != targetResolutionWidth || scaledH != targetResolutionHeight
        targetResolutionWidth = scaledW
        targetResolutionHeight = scaledH

        val surfaceMismatch = reportedSurfaceWidth > 0 && reportedSurfaceHeight > 0 &&
            (reportedSurfaceWidth != scaledW || reportedSurfaceHeight != scaledH)
        if (targetChanged || surfaceMismatch || (reportedSurfaceWidth == 0 && reportedSurfaceHeight == 0)) {
            if (reportedSurfaceWidth != scaledW || reportedSurfaceHeight != scaledH) {
                gameSurfaceView?.holder?.setFixedSize(scaledW, scaledH)
                gameTextureView?.surfaceTexture?.setDefaultBufferSize(scaledW, scaledH)
            }
        }
        if (targetChanged || currentSurfaceWidth != scaledW || currentSurfaceHeight != scaledH) {
            publishWindowResolution(scaledW, scaledH)
        }
    }

    private fun onGameSurfaceDestroyed() {
        lastFrameRateSurface = null
        lastFrameRateHz = -1f
        lastFrameRateVsync = false
        lastFrameRateTargetFps = -1
        val ptr = activeNativeWindowPtr
        activeNativeWindowPtr = 0L
        if (ptr != 0L) {
            DomreiJliRunner.releaseNativeWindowPointer(ptr)
        }
    }

    /** Switches the game window to the device's highest-refresh display mode matching its active resolution. */
    private fun applyMaxRefreshRate() {
        val refreshRate = HyperOsDisplayOptimizer.applyPreferredRefreshRate(this, targetFps)
        activeMaxRefreshRate = refreshRate
        System.setProperty("domrei.refreshRate", refreshRate.toString())
        val targetDurationNanos = HyperOsDisplayOptimizer.computeAdpfTargetDurationNanos(
            refreshRate = refreshRate,
            surfaceVsync = surfaceVsync,
        )
        renderHintSession?.updateTargetRefreshRate(refreshRate)
        val buf = inputMmap
        if (buf != null) {
            synchronized(inputLock) {
                runCatching { buf.putLong(24, targetDurationNanos) }
            }
        }
    }

    private fun applyActiveSurfaceFrameRate() {
        val activeSurface = when {
            gameSurfaceView?.holder?.surface?.isValid == true -> gameSurfaceView?.holder?.surface
            textureSurface?.isValid == true -> textureSurface
            else -> null
        } ?: return
        applySurfaceFrameRateIfChanged(activeSurface)
    }

    /** Avoids re-voting the same SurfaceFlinger frame rate on every focus/display callback. */
    private fun applySurfaceFrameRateIfChanged(surface: Surface) {
        if (surface === lastFrameRateSurface &&
            activeMaxRefreshRate == lastFrameRateHz &&
            surfaceVsync == lastFrameRateVsync &&
            targetFps == lastFrameRateTargetFps
        ) {
            return
        }
        HyperOsDisplayOptimizer.applySurfaceFrameRate(
            surface = surface,
            refreshRate = activeMaxRefreshRate,
            surfaceVsync = surfaceVsync,
            targetFps = targetFps,
        )
        lastFrameRateSurface = surface
        lastFrameRateHz = activeMaxRefreshRate
        lastFrameRateVsync = surfaceVsync
        lastFrameRateTargetFps = targetFps
    }

    private fun registerDisplayListener() {
        if (displayListener != null) return
        val dm = getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                val activeDisplayId = HyperOsDisplayOptimizer.resolveActivityDisplay(this@GameActivity)?.displayId
                if (activeDisplayId == null || activeDisplayId == displayId) {
                    applyMaxRefreshRate()
                    applyActiveSurfaceFrameRate()
                }
            }
        }
        displayListener = listener
        runCatching { dm.registerDisplayListener(listener, mainHandler) }
    }

    private fun unregisterDisplayListener() {
        val listener = displayListener ?: return
        displayListener = null
        runCatching { getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(listener) }
    }

    override fun onDestroy() {
        stopFpsMeasurement()
        unregisterDisplayListener()
        unregisterBackAsEscapeHandler()
        logPollingActive = false
        ioExecutor.shutdown()
        runCatching { renderHintSession?.close() }
        renderHintSession = null
        val ptr = activeNativeWindowPtr
        activeNativeWindowPtr = 0L
        if (ptr != 0L) {
            DomreiJliRunner.releaseNativeWindowPointer(ptr)
        }
        super.onDestroy()
    }

    private fun handleSystemBack() {
        if (::sidebarOverlay.isInitialized && sidebarOverlay.isExpanded) {
            sidebarOverlay.collapse()
        } else {
            tapGlfwKey(GLFW_KEY_ESCAPE)
        }
    }

    private fun registerBackAsEscapeHandler() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback {
                handleSystemBack()
            }
            backInvokedCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }
    }

    private fun unregisterBackAsEscapeHandler() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (backInvokedCallback as? OnBackInvokedCallback)?.let { callback ->
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
            }
            backInvokedCallback = null
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                handleSystemBack()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        handleSystemBack()
    }

    companion object {
        private const val GLFW_KEY_ESCAPE = 256
        private const val PREFS_GAME_OVERLAY = "domrei_game_overlay_prefs"
        private const val PREFS_APPEARANCE = "domrei_appearance"
        private const val KEY_ACCENT_ARGB = "accent_color_argb"
        private const val DEFAULT_ACCENT_ARGB = 0xFF7CC4FF.toInt()
        private const val KEY_FPS_DISPLAY_ENABLED = "fps_display_enabled"
        private const val KEY_CONTROLS_HIDDEN = "controls_hidden"
        private const val KEY_SIDEBAR_EDGE = "sidebar_edge"
        private const val KEY_SIDEBAR_FRACTION = "sidebar_fraction"
    }

    private fun startMinecraftJvmThread(nativeWindowPtr: Long, surfaceWidth: Int, surfaceHeight: Int) {
        val currentSpecFile = specFile ?: return
        val currentLogFile = logFile ?: return

        thread(name = "Domrei-OpenJDK-Main", isDaemon = false) {
            // Keep the main Minecraft / GL thread at display priority on fast cores while letting
            // Android's EAS scheduler manage CPU frequencies and allowing background threads on all cores.
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            renderHintSession = null
            val rawSpec = initialLaunchSpec ?: runCatching {
                DomreiJvmService.deserializeLaunchSpec(JSONObject(currentSpecFile.readText()))
            }.getOrElse { err ->
                appendDirectLog(currentLogFile, "[GameActivity] Failed to parse launch spec: ${err.message}")
                return@thread
            }

            // Update window dimensions to match actual SurfaceView resolution
            val updatedJvmArgs = rawSpec.jvmArguments.map { arg ->
                when {
                    arg.startsWith("-Dglfwstub.windowWidth=") -> "-Dglfwstub.windowWidth=$surfaceWidth"
                    arg.startsWith("-Dglfwstub.windowHeight=") -> "-Dglfwstub.windowHeight=$surfaceHeight"
                    arg.startsWith("-Ddomrei.window.width=") -> "-Ddomrei.window.width=$surfaceWidth"
                    arg.startsWith("-Ddomrei.window.height=") -> "-Ddomrei.window.height=$surfaceHeight"
                    else -> arg
                }
            }.toMutableList()
            val refreshRate = System.getProperty("domrei.refreshRate")
            if (refreshRate != null) {
                updatedJvmArgs += "-Ddomrei.refreshRate=$refreshRate"
            }
            val updatedEnv = rawSpec.environment.toMutableMap().apply {
                put("DOMREI_WINDOW_WIDTH", surfaceWidth.toString())
                put("DOMREI_WINDOW_HEIGHT", surfaceHeight.toString())
                if (refreshRate != null) {
                    put("DOMREI_REFRESH_RATE", refreshRate)
                }
            }
            val spec = rawSpec.copy(
                jvmArguments = updatedJvmArgs,
                environment = updatedEnv
            )

            val exitFile = File(spec.gameDir, DomreiJvmService.EXIT_FILE_NAME)
            exitFile.delete()

            appendDirectLog(
                currentLogFile,
                "[GameActivity] Surface ready (${surfaceWidth}x${surfaceHeight}, ANativeWindow=0x${java.lang.Long.toHexString(nativeWindowPtr)}), starting OpenJDK ${spec.runtime.version.major} (PID ${Process.myPid()})"
            )

            val exitCode = runCatching {
                DomreiJliRunner.launchInCurrentProcess(
                    spec = spec,
                    logFile = currentLogFile,
                    nativeWindowPtr = nativeWindowPtr,
                    nativeLibraryDir = applicationInfo.nativeLibraryDir?.let { File(it) }
                ) { diag ->
                    appendDirectLog(currentLogFile, diag)
                }
            }.getOrElse { error ->
                appendDirectLog(currentLogFile, "[GameActivity] Fatal JLI_Launch error: ${error.stackTraceToString()}")
                -1
            }

            appendDirectLog(currentLogFile, "[GameActivity] JLI_Launch returned exit code $exitCode")
            runCatching { exitFile.writeText(exitCode.toString()) }
        }
    }

    private fun setFpsOverlayEnabled(enabled: Boolean) {
        if (!::fpsBadgeView.isInitialized) return
        fpsBadgeView.visibility = if (enabled) View.VISIBLE else View.GONE
        if (enabled) {
            startFpsMeasurement()
        } else {
            stopFpsMeasurement()
        }
    }

    private fun startFpsMeasurement() {
        if (fpsMeasuringActive) return
        fpsMeasuringActive = true
        fpsWindowStartNanos = System.nanoTime()
        fpsFrameCount = 0
        lastObservedSwapCount = readSwapFrameCount()
        if (gameTextureView == null || inputMmap != null) {
            val runnable = object : Runnable {
                override fun run() {
                    if (!fpsMeasuringActive) return
                    val now = System.nanoTime()
                    val elapsed = (now - fpsWindowStartNanos).coerceAtLeast(1L)
                    val currentSwaps = readSwapFrameCount()
                    val deltaFrames = (currentSwaps - lastObservedSwapCount).coerceAtLeast(0L).toInt()
                    lastObservedSwapCount = currentSwaps
                    fpsWindowStartNanos = now
                    val fps = GameSidebarMath.computeFps(deltaFrames, elapsed)
                    if (fps != lastDisplayedFps) {
                        lastDisplayedFps = fps
                        fpsBadgeView.text = getString(R.string.game_fps_badge_format, fps)
                    }
                    mainHandler.postDelayed(this, 500L)
                }
            }
            fpsPollRunnable = runnable
            mainHandler.postDelayed(runnable, 500L)
        }
    }

    private fun stopFpsMeasurement() {
        fpsMeasuringActive = false
        fpsPollRunnable?.let { mainHandler.removeCallbacks(it) }
        fpsPollRunnable = null
        fpsFrameCount = 0
        fpsWindowStartNanos = 0L
        lastObservedSwapCount = 0L
        lastDisplayedFps = -1
    }

    private fun readSwapFrameCount(): Long {
        val buf = inputMmap ?: return 0L
        return try {
            buf.getLong(32).coerceAtLeast(0L)
        } catch (_: Throwable) {
            0L
        }
    }

    private fun recordFpsFrameTick(nowNanos: Long) {
        if (fpsPollRunnable != null) return
        if (fpsWindowStartNanos == 0L) {
            fpsWindowStartNanos = nowNanos
            return
        }
        fpsFrameCount++
        val elapsedNanos = nowNanos - fpsWindowStartNanos
        if (elapsedNanos >= 500_000_000L) {
            val fps = GameSidebarMath.computeFps(fpsFrameCount, elapsedNanos)
            fpsWindowStartNanos = nowNanos
            fpsFrameCount = 0
            if (fps != lastDisplayedFps) {
                lastDisplayedFps = fps
                fpsBadgeView.text = getString(R.string.game_fps_badge_format, fps)
            }
        }
    }

    private fun startLogTailer() {
        val currentLogFile = logFile ?: return
        logPollingActive = true
        thread(name = "Domrei-GameActivity-LogWatcher", isDaemon = true) {
            var pointer = 0L
            val batchLines = ArrayList<String>(32)
            while (logPollingActive && !autoHiddenLogsOnGlCreated) {
                if (currentLogFile.isFile && currentLogFile.length() > pointer) {
                    batchLines.clear()
                    runCatching {
                        pointer = com.domrei.gameengine.log.EngineLogManager.readNewLines(
                            file = currentLogFile,
                            fromPointer = pointer,
                            outLines = batchLines,
                            maxCatchUpBytes = 0L,
                            tailWindowBytes = 16 * 1024L,
                        )
                    }
                    for (i in 0 until batchLines.size) {
                        val line = batchLines[i]
                        if (line.contains("[DomreiGLFW] Attached EGL WindowSurface") ||
                            line.contains("Sound engine started")
                        ) {
                            autoHiddenLogsOnGlCreated = true
                            HyperOsDisplayOptimizer.updateGameState(
                                this@GameActivity,
                                isLoading = false,
                                uninterrupted = true,
                            )
                            break
                        }
                    }
                }
                if (logPollingActive && !autoHiddenLogsOnGlCreated) {
                    Thread.sleep(350L)
                }
            }
        }
    }

    override fun finish() {
        super.finish()
        disableActivityWindowTransitions()
    }

    private fun disableActivityWindowTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveFullscreen() {
        val inMultiWindow = isInMultiWindowMode
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                if (inMultiWindow) {
                    controller.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                } else {
                    controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    controller.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        } else if (!inMultiWindow) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    private fun appendDirectLog(logFile: File, line: String) {
        runCatching {
            logFile.parentFile?.mkdirs()
            FileOutputStream(logFile, true).use { fos ->
                fos.write((line + "\n").toByteArray(Charsets.UTF_8))
                fos.flush()
            }
        }
    }

    private fun initInputBridgeBuffer() {
        runCatching {
            val tmpDir = File(filesDir, "tmp").apply { mkdirs() }
            val mmapFile = File(tmpDir, "domrei_input.mmap")
            RandomAccessFile(mmapFile, "rw").use { raf ->
                raf.setLength(1024L)
                val buf = raf.channel.map(FileChannel.MapMode.READ_WRITE, 0, 1024L)
                buf.order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until 256) {
                    buf.putInt(i * 4, 0)
                }
                inputMmap = buf
            }
        }
    }

    private fun tapGlfwKey(glfwKey: Int) {
        writeInputEvent(type = 3, p1 = glfwKey, p2 = 0, p3 = 1, f1 = 0f, f2 = 0f)
        writeInputEvent(type = 3, p1 = glfwKey, p2 = 0, p3 = 0, f1 = 0f, f2 = 0f)
    }

    private fun isCursorGrabbed(): Boolean {
        val buf = inputMmap ?: return false
        return try {
            buf.getInt(8) == 1
        } catch (_: Throwable) {
            false
        }
    }

    private fun enableSplitTouchOnWindowHierarchy() {
        (window.decorView as? ViewGroup)?.isMotionEventSplittingEnabled = true
        (findViewById<View>(android.R.id.content) as? ViewGroup)?.isMotionEventSplittingEnabled = true
    }

    private fun handleOverlayCameraLookDelta(dx: Float, dy: Float) {
        if (!isCursorGrabbed()) return
        virtualLookX += dx * 1.35f
        virtualLookY += dy * 1.35f
        writeInputEvent(type = 1, p1 = 0, p2 = 0, p3 = 0, f1 = virtualLookX, f2 = virtualLookY)
    }

    private fun handleSurfaceTouchEvent(event: MotionEvent) {
        val actionMasked = event.actionMasked
        if (isCursorGrabbed()) {
            // In-game 3D camera look mode: track a specific pointer ID across multi-touch so
            // simultaneously touching controls or lifting another finger never causes camera jumps.
            when (actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    surfaceActivePointerId = event.getPointerId(0)
                    lastTouchX = event.getX(0)
                    lastTouchY = event.getY(0)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (surfaceActivePointerId == MotionEvent.INVALID_POINTER_ID) {
                        val idx = event.actionIndex
                        surfaceActivePointerId = event.getPointerId(idx)
                        lastTouchX = event.getX(idx)
                        lastTouchY = event.getY(idx)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = if (surfaceActivePointerId != MotionEvent.INVALID_POINTER_ID) {
                        event.findPointerIndex(surfaceActivePointerId)
                    } else {
                        0
                    }
                    if (idx < 0) return
                    val rawX = event.getX(idx)
                    val rawY = event.getY(idx)
                    val dx = (rawX - lastTouchX) * 1.35f
                    val dy = (rawY - lastTouchY) * 1.35f
                    lastTouchX = rawX
                    lastTouchY = rawY
                    virtualLookX += dx
                    virtualLookY += dy
                    writeInputEvent(type = 1, p1 = 0, p2 = 0, p3 = 0, f1 = virtualLookX, f2 = virtualLookY)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val leavingIndex = event.actionIndex
                    val leavingId = event.getPointerId(leavingIndex)
                    if (leavingId == surfaceActivePointerId) {
                        var nextIdx = -1
                        for (i in 0 until event.pointerCount) {
                            if (i != leavingIndex) {
                                nextIdx = i
                                break
                            }
                        }
                        if (nextIdx >= 0) {
                            surfaceActivePointerId = event.getPointerId(nextIdx)
                            lastTouchX = event.getX(nextIdx)
                            lastTouchY = event.getY(nextIdx)
                        } else {
                            surfaceActivePointerId = MotionEvent.INVALID_POINTER_ID
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    surfaceActivePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
        } else {
            // GUI / Menu cursor mode: scale screen touch coordinates to match internal surface resolution
            val viewW = surfaceHostView?.width?.takeIf { it > 0 } ?: 1
            val viewH = surfaceHostView?.height?.takeIf { it > 0 } ?: 1
            val targetW = when {
                currentSurfaceWidth > 0 -> currentSurfaceWidth
                targetResolutionWidth > 0 -> targetResolutionWidth
                else -> viewW
            }
            val targetH = when {
                currentSurfaceHeight > 0 -> currentSurfaceHeight
                targetResolutionHeight > 0 -> targetResolutionHeight
                else -> viewH
            }
            val scaleX = targetW.toFloat() / viewW.toFloat()
            val scaleY = targetH.toFloat() / viewH.toFloat()

            when (actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    surfaceActivePointerId = event.getPointerId(0)
                    val x = event.getX(0) * scaleX
                    val y = event.getY(0) * scaleY
                    virtualLookX = x
                    virtualLookY = y
                    writeInputEvent(type = 1, p1 = 0, p2 = 0, p3 = 0, f1 = x, f2 = y)
                    writeInputEvent(type = 2, p1 = 0, p2 = 1, p3 = 0, f1 = x, f2 = y)
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = if (surfaceActivePointerId != MotionEvent.INVALID_POINTER_ID) {
                        event.findPointerIndex(surfaceActivePointerId)
                    } else {
                        0
                    }
                    if (idx < 0) return
                    val x = event.getX(idx) * scaleX
                    val y = event.getY(idx) * scaleY
                    virtualLookX = x
                    virtualLookY = y
                    writeInputEvent(type = 1, p1 = 0, p2 = 0, p3 = 0, f1 = x, f2 = y)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == surfaceActivePointerId) {
                        surfaceActivePointerId = MotionEvent.INVALID_POINTER_ID
                        writeInputEvent(type = 2, p1 = 0, p2 = 0, p3 = 0, f1 = virtualLookX, f2 = virtualLookY)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    surfaceActivePointerId = MotionEvent.INVALID_POINTER_ID
                    val idx = event.actionIndex
                    val x = event.getX(idx) * scaleX
                    val y = event.getY(idx) * scaleY
                    virtualLookX = x
                    virtualLookY = y
                    writeInputEvent(type = 2, p1 = 0, p2 = 0, p3 = 0, f1 = x, f2 = y)
                }
            }
        }
    }

    private fun writeInputEvent(type: Int, p1: Int, p2: Int, p3: Int, f1: Float, f2: Float) {
        val buf = inputMmap ?: return
        synchronized(inputLock) {
            try {
                val writeIdx = buf.getInt(0)
                val readIdx = buf.getInt(4)
                // SPSC-safe touch move coalescing: when >=2 unread entries exist and tail is also a cursor
                // move (`type == 1`), overwrite its coordinates instead of flooding the 32-slot ring buffer.
                if (type == 1 && (writeIdx - readIdx) >= 2) {
                    val prevSlotOffset = 64 + ((writeIdx - 1) and 31) * 24
                    if (buf.getInt(prevSlotOffset) == 1) {
                        buf.putFloat(prevSlotOffset + 16, f1)
                        buf.putFloat(prevSlotOffset + 20, f2)
                        return
                    }
                }
                val slotOffset = 64 + (writeIdx and 31) * 24
                buf.putInt(slotOffset, type)
                buf.putInt(slotOffset + 4, p1)
                buf.putInt(slotOffset + 8, p2)
                buf.putInt(slotOffset + 12, p3)
                buf.putFloat(slotOffset + 16, f1)
                buf.putFloat(slotOffset + 20, f2)
                buf.putInt(0, writeIdx + 1)
            } catch (_: Throwable) {
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }
}
