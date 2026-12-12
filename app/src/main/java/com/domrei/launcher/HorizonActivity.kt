package com.domrei.launcher

import android.app.Dialog
import android.app.NativeActivity
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.domrei.gameengine.GameSidebarEdge
import com.domrei.launcher.hud.HorizonOverlayMode
import com.domrei.launcher.hud.HorizonSidebarOverlay
import com.domrei.gameengine.HyperOsDisplayOptimizer
import com.domrei.gameengine.controls.GameControlLayoutDocument
import com.domrei.launcher.hud.HorizonControlOverlay
import com.domrei.gameengine.controls.GameControlsStore
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.roundToInt

/**
 * Horizon's native client, started by [HorizonLauncher].
 *
 * `android.app.NativeActivity` spawns the JVM glue thread that calls the client's `android_main`.
 * Rust sizes that thread from `RUST_MIN_STACK` when it is first spawned, so set it before
 * `super.onCreate` loads the native library: the guest needs a large stack (160 MiB), and on the
 * default 2 MiB one ART's JNI stack check sees the client's own stack mapping as an overflow and
 * throws `StackOverflowError` (audio, keyboard, clipboard).
 */
class HorizonActivity : NativeActivity() {
    private var loading: HorizonLoadingDialog? = null
    private var logFile: File? = null
    private var gameplayStarted = false
    private var inputRing: HorizonInputRing? = null
    private var controlsRoot: HorizonTouchRoot? = null
    private var controls: HorizonControlOverlay? = null
    private var sidebar: HorizonSidebarOverlay? = null
    private var controlsDialog: Dialog? = null
    private var imeHost: HorizonImeHost? = null
    /** The instance's game folder: its graphics settings and options.txt live there. */
    private var horizonGameDir: File? = null
    private val handler = Handler(Looper.getMainLooper())
    private var imeShown = false
    private val imePoll = object : Runnable {
        override fun run() {
            val ring = inputRing
            if (ring != null) {
                val wanted = ring.imeWanted()
                if (wanted != imeShown) {
                    imeShown = wanted
                    HorizonLog.note("soft keyboard ${if (wanted) "shown" else "hidden"}")
                    // HorizonImeHost's editor lives in the activity window, while the HUD dialog
                    // carries FLAG_ALT_FOCUSABLE_IM: the system keyboard is layered above both.
                    // The HUD stays full screen underneath and keeps its touches.
                    if (wanted) {
                        onSoftKeyboardChanged(true)
                        imeHost?.show()
                    } else {
                        imeHost?.hide()
                        onSoftKeyboardChanged(false)
                    }
                }
                // A window switch can hide the IME once; put it back while the game still wants it.
                if (wanted) imeHost?.ensureShown()
            }
            // The client flips the screen flag; redraw so the pointer appears in menus and
            // disappears over the world even if no touch has arrived since.
            controlsRoot?.let { if (it.mouseMode) it.invalidate() }
            handler.postDelayed(this, 400L)
        }
    }

    /**
     * The keyboard is a system window above every app window, and the HUD never resizes or pans
     * for it: it stays full screen underneath, exactly as laid out. The only work left is to drop
     * a gesture the HUD was tracking when the keyboard appears over the lower part of the screen,
     * so a held control is not left pressed.
     */
    private fun onSoftKeyboardChanged(shown: Boolean) {
        if (shown) controlsRoot?.cancelTouches()
        HorizonLog.note("hud unchanged (${if (shown) "keyboard over it" else "keyboard gone"})")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // This activity owns a private process (the manifest sets :horizon), which does not inherit
        // the launcher's environment. Apply it before super.onCreate loads libmain.so and starts the
        // glue thread that calls android_main.
        applyLaunchEnvironment(intent)
        runCatching {
            Os.setenv("RUST_MIN_STACK", (160L * 1024 * 1024).toString(), true)
        }
        HorizonLog.attach(intent?.getStringExtra(EXTRA_LOG_FILE)?.let(::File))
        horizonGameDir = intent?.getBundleExtra(EXTRA_ENV)
            ?.getString("HORIZON_GAME_DIR")?.let(::File)
        logFile = HorizonLog.file
        // The loader's failure message is otherwise only in logcat, which is unavailable on a
        // sideloaded device: record it where the launcher's log tools can pick it up.
        HorizonLog.note("activity onCreate: loading libmain.so")
        try {
            super.onCreate(savedInstanceState)
        } catch (error: Throwable) {
            HorizonLog.note(
                "native library load failed: ${error.javaClass.name}: ${error.message}",
            )
            throw error
        }
        // The Java engine's GameActivity does the same: the game is interactive, so the system
        // screen timeout must not pause it (and end the native loop) while it is on screen.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Edge-to-edge into the camera cutout, with the status and navigation bars hidden, exactly
        // as the Java game and the launcher do. Without it the black native window stops below the
        // nav bar and a punch-hole leaves a black corner.
        // The launcher's Display settings apply here as well: the notch switch decides whether
        // the game window may extend into the cutout, and sustained performance caps the SoC the
        // same way the Java engine asks for it.
        val displayPreferences = DisplayPreferences(this, DisplayScope.HORIZON)
        configureFullScreenWithCutout(ignoreNotch = displayPreferences.loadIgnoreNotch())
        runCatching {
            window.setSustainedPerformanceMode(displayPreferences.loadSustainedPerformanceMode())
        }
        // Never pan or resize the game window for the IME: the client owns its surface and would
        // reconfigure the swapchain. The keyboard simply appears over the picture.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        // HyperOS treats a registered gameplay session differently from an unknown native
        // surface; the Java engine marks it the same way when its GL surface appears.
        HyperOsDisplayOptimizer.updateGameState(this, isLoading = true, uninterrupted = false)
        HorizonLog.note("activity created")
        // The same touch HUD and layout document the Java engine uses. It has to be its own window:
        // NativeActivity takes the window's surface and input queue, so a view on its content is
        // never drawn and never touched. Shown first, the loading dialog created below covers it
        // until the client presents its first frame.
        setUpTouchControls()
        // Cover the native window from the moment it appears until the client presents its first
        // frame. Prepare can take minutes on the first launch, and the client's own startup takes
        // tens of seconds after that; a black, unresponsive window in between invites Android's
        // ANR dialog. This dialog owns a responsive window and shows the latest log line.
        window.decorView.post {
            if (!isFinishing && !isDestroyed && loading == null) {
                runCatching {
                    loading = HorizonLoadingDialog(
                        this,
                        onFirstFrame = {
                            gameplayStarted = true
                            HyperOsDisplayOptimizer.updateGameState(
                                this,
                                isLoading = false,
                                uninterrupted = true,
                            )
                        },
                    ).also { it.show() }
                }
            }
        }
    }

    /**
     * Puts Domrei's touch HUD over the native window and sends its input to the client through the
     * shared ring [HorizonInputRing]. The layout document is the one the control-layout editor
     * saves, so a Horizon instance shares the player's layouts with every other instance.
     *
     * It is a full-screen `Dialog` rather than a view on the activity: `NativeActivity` owns the
     * window surface and its input queue, so a content view would be invisible and untouchable
     * (see the AOSP `NativeActivity.onCreate`, which calls `takeSurface`/`takeInputQueue`). A dialog
     * gets its own window and input channel, like the loading dialog and the Java engine's overlay.
     */
    private fun setUpTouchControls() {
        val file = intent?.getBundleExtra(EXTRA_ENV)?.getString("HORIZON_INPUT_FILE")?.let(::File)
            ?: return
        val ring = runCatching { HorizonInputRing(file) }.getOrNull() ?: return
        inputRing = ring
        handler.removeCallbacks(imePoll)
        handler.postDelayed(imePoll, 500L)
        imeHost = HorizonImeHost(this, ring)
        val overlayPrefs = HorizonGraphics.overlayPreferences(this)
        val gameDir = horizonGameDir
        val hidden = overlayPrefs.getBoolean(KEY_CONTROLS_HIDDEN, false)
        val accent = getSharedPreferences(PREFS_APPEARANCE, MODE_PRIVATE)
            .getInt(KEY_ACCENT_ARGB, DEFAULT_ACCENT_ARGB)
        val store = GameControlsStore(this)
        val index = store.loadIndex(this)
        val document = usableDocument(store, index.selectedLayoutId)
        HorizonLog.note(
            "touch controls: ${document.buttons.size} buttons, ${document.dpads.size} dpads, " +
                "${document.joysticks.size} joysticks, hidden=$hidden",
        )

        val overlay = HorizonControlOverlay(
            context = this,
            accentColor = accent,
            onGlfwKeyEvent = { glfwKeyCode, pressed -> ring.key(glfwKeyCode, pressed) },
            onGlfwMouseButton = { buttonIndex, pressed -> ring.mouseButton(buttonIndex, pressed) },
            onCameraLookDelta = { dx, dy -> ring.look(dx, dy) },
        ).apply {
            debugSink = { HorizonLog.note(it) }
            setLayoutDocument(document)
            setControlsHidden(hidden)
        }

        val mouseMode = overlayPrefs.getBoolean(KEY_MOUSE_MODE, false)
        val gestureEnabled = HorizonGraphics.gestureEnabled(this)
        val cursorSpeed = overlayPrefs.getInt(KEY_CURSOR_SPEED, DEFAULT_CURSOR_SPEED)
            .coerceIn(25, 200)
        // Empty-screen touches the controls and the sidebar leave alone: a camera drag in a world,
        // a pointer in a screen, a click on a tap. The Java engine gets these from its game surface.
        val root = HorizonTouchRoot(this).apply {
            this.mouseMode = mouseMode
            this.gestureMode = gestureEnabled
            pointerSpeed = cursorSpeed / 100f
            cursorAllowed = { ring.guiWanted() }
            onPointer = { x, y, down -> ring.pointer(x, y, down) }
            onLook = { dx, dy -> ring.look(dx, dy) }
            onScroll = { dx, dy -> ring.scroll(dx, dy) }
            onTap = { x, y ->
                ring.pointer(x, y, true)
                ring.mouseButton(0, true)
                ring.mouseButton(0, false)
                ring.pointer(x, y, false)
            }
        }
        overlay.onEmptyTouch = { event -> root.handleEmptyTouch(event) }
        root.addView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val savedEdge = overlayPrefs.getString(KEY_SIDEBAR_EDGE, GameSidebarEdge.LEFT.name)
        val sidebarView = HorizonSidebarOverlay(
            context = this,
            accentColor = accent,
            initialEdge = GameSidebarEdge.entries.firstOrNull { it.name == savedEdge } ?: GameSidebarEdge.LEFT,
            initialEdgeFraction = overlayPrefs.getFloat(KEY_SIDEBAR_FRACTION, 0.5f),
            // The launcher's Display resolution, and the performance overlay the client draws
            // from its own graphics settings. The client reloads the file when it changes, so
            // the sidebar's controls apply to the running game.
            initialResolutionScale = DisplayPreferences(this, DisplayScope.HORIZON).loadResolutionScale(),
            initialOverlayMode = if (
                overlayPrefs.getBoolean(HorizonGraphics.KEY_FPS_DISPLAY_ENABLED, false)
            ) {
                HorizonOverlayMode.fromFileValue(HorizonGraphics.fpsOverlayMode(this))
            } else {
                HorizonOverlayMode.OFF
            },
            initialControlsHidden = hidden,
            initialMouseMode = mouseMode,
            initialGestureEnabled = gestureEnabled,
            initialCursorSpeed = cursorSpeed,
            initialControlLayouts = index.layouts,
            initialSelectedControlLayoutId = index.selectedLayoutId,
            resolveResolutionPreview = { scale ->
                // Horizon renders at its graphics resolution scale, from 50% up; below that the
                // client clamps, so show what it will really use.
                val factor = scale.coerceIn(50, 200) / 100f
                val width = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val height = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                (width * factor).roundToInt() to (height * factor).roundToInt()
            },
            onEdgeCommitted = { edge, fraction ->
                overlayPrefs.edit()
                    .putString(KEY_SIDEBAR_EDGE, edge.name)
                    .putFloat(KEY_SIDEBAR_FRACTION, fraction)
                    .apply()
            },
            onResolutionScaleCommitted = { scale ->
                DisplayPreferences(this, DisplayScope.HORIZON).saveResolutionScale(scale)
                gameDir?.let { HorizonGraphics.setResolutionScale(it, scale) }
            },
            onOverlayModeChanged = { mode ->
                overlayPrefs.edit()
                    .putBoolean(
                        HorizonGraphics.KEY_FPS_DISPLAY_ENABLED,
                        mode != HorizonOverlayMode.OFF,
                    )
                    .putString(HorizonGraphics.KEY_FPS_OVERLAY_MODE, mode.fileValue)
                    .apply()
                gameDir?.let { HorizonGraphics.setOverlayMode(it, mode.fileValue) }
            },
            onControlsHiddenChanged = { controlsHidden ->
                overlay.setControlsHidden(controlsHidden)
                overlayPrefs.edit().putBoolean(KEY_CONTROLS_HIDDEN, controlsHidden).apply()
            },
            onMouseModeChanged = { enabled ->
                root.mouseMode = enabled
                overlayPrefs.edit().putBoolean(KEY_MOUSE_MODE, enabled).apply()
            },
            onGestureChanged = { enabled ->
                root.gestureMode = enabled
                HorizonGraphics.setGestureEnabled(this, enabled)
                gameDir?.let { HorizonGraphics.setGestureEnabled(it, enabled) }
            },
            onCursorSpeedChanged = { percent ->
                root.pointerSpeed = percent / 100f
                overlayPrefs.edit().putInt(KEY_CURSOR_SPEED, percent).apply()
            },
            onControlLayoutSelected = { summary ->
                store.selectLayout(summary.id, this)
                overlay.setLayoutDocument(usableDocument(store, summary.id))
            },
        ).apply { bringToFront() }
        root.addView(
            sidebarView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen).apply {
            setContentView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            setCancelable(false)
            setCanceledOnTouchOutside(false)
            window?.apply {
                // The HUD wants touches, not key focus: the native window keeps focus so its
                // hardware keys, back gesture and IME still reach the client.
                addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                // FLAG_NOT_FOCUSABLE alone puts the HUD on top of the IME (the docs say it is
                // "typically Z-ordered on top of the input method"). ALT_FOCUSABLE_IM inverts
                // that for a non-focusable window: the keyboard is layered above the HUD, so the
                // keys are never covered, while the HUD itself stays full screen underneath.
                addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                // The HUD is simple and static between touches. Render it on the CPU instead of
                // HWUI's GPU pipeline: the native Vulkan client keeps the Adreno GPU busy, and a
                // hardware-accelerated HUD can wait seconds for a frame while input backs up
                // (an input-dispatch ANR).
                clearFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
                setFormat(PixelFormat.TRANSLUCENT)
                setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                )
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0f)
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            }
        }
        applyFullscreenTo(dialog)
        runCatching { dialog.show() }
            .onSuccess {
                controlsRoot = root
                controls = overlay
                sidebar = sidebarView
                controlsDialog = dialog
                root.postDelayed({
                    HorizonLog.note(
                        "hud size root=${root.width}x${root.height} " +
                            "overlay=${overlay.width}x${overlay.height}",
                    )
                }, 500L)
            }
            .onFailure {
                HorizonLog.note("touch controls could not be shown: $it")
            }
    }

    /** The editor's saved layout for [layoutId]; an empty one when nothing is saved (no controls). */
    private fun usableDocument(store: GameControlsStore, layoutId: String): GameControlLayoutDocument =
        store.loadDocument(layoutId)

    /** Edge-to-edge into the cutout, with the system bars hidden, for the HUD's own window. */
    private fun applyFullscreenTo(dialog: Dialog) {
        val window = dialog.window ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onDestroy() {
        // The client's own graphics screen may have changed resolution scale or the FPS overlay:
        // take those back into the launcher's stores before the process goes.
        horizonGameDir?.let { HorizonGraphics.syncToLauncher(this, it) }
        HorizonLog.note("activity destroyed (finishing=$isFinishing)")
        HorizonLog.note("engine log tail: ${engineLogTail().take(1200)}")
        handler.removeCallbacks(imePoll)
        imeHost?.dismiss()
        imeHost = null
        loading?.dismiss()
        loading = null
        runCatching { controlsDialog?.dismiss() }
        controlsDialog = null
        controlsRoot = null
        sidebar = null
        controls?.let { overlay -> (overlay.parent as? ViewGroup)?.removeView(overlay) }
        controls = null
        inputRing = null
        super.onDestroy()
        // NativeActivity has waited for android_main to stop; its last lines are in latest.log.
        logFile?.let { HorizonLog.stopIf(it) }
        logFile = null
        // The native client installs process-wide state (the engine platform socket and the
        // registration seal) that cannot be installed twice. This activity owns a private process
        // (the manifest sets :horizon), so end it here: the next launch gets a fresh one instead
        // of a second android_main that exits(1) a moment after the menu. The launcher process,
        // and its log tailer, are untouched.
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    /** Applies the `HORIZON_*` environment the launcher sent as extras, before the library loads. */
    private fun applyLaunchEnvironment(intent: Intent?) {
        val env = intent?.getBundleExtra(EXTRA_ENV) ?: return
        for (key in env.keySet()) {
            val value = env.getString(key) ?: continue
            runCatching { Os.setenv(key, value, true) }
        }
    }

    override fun onResume() {
        super.onResume()
        HorizonLog.note("activity resumed")
        // A transient swipe can reveal the bars; put them back when the game returns.
        hideSystemBarsImmersive()
        controlsDialog?.let { applyFullscreenTo(it) }
        HyperOsDisplayOptimizer.updateGameState(
            this,
            isLoading = !gameplayStarted,
            uninterrupted = gameplayStarted,
        )
    }

    override fun onPause() {
        HorizonLog.note("activity paused (finishing=$isFinishing)")
        HyperOsDisplayOptimizer.updateGameState(this, isLoading = false, uninterrupted = false)
        super.onPause()
    }

    override fun onStop() {
        HorizonLog.note("activity stopped (finishing=$isFinishing)")
        super.onStop()
    }

    /** Startup is not a screen to leave with Back; the client's own pause/exit handles it later. */
    @Suppress("DEPRECATION")
    @Deprecated("Startup Back is not a way out of the loading screen.")
    override fun onBackPressed() {
        HorizonLog.note("back pressed (gameplayStarted=$gameplayStarted)")
        if (!gameplayStarted) return
        super.onBackPressed()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        HorizonLog.note("window focus: $hasFocus")
        if (hasFocus) {
            hideSystemBarsImmersive()
            controlsDialog?.let { applyFullscreenTo(it) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        HorizonLog.note(
            "configuration changed (orientation=${newConfig.orientation}, " +
                "screen=${newConfig.screenWidthDp}x${newConfig.screenHeightDp})",
        )
    }

    override fun onTrimMemory(level: Int) {
        HorizonLog.note("memory trim: ${trimLabel(level)} ($level)")
        super.onTrimMemory(level)
    }

    override fun onLowMemory() {
        HorizonLog.note("the system reports low memory")
        super.onLowMemory()
    }

    /**
     * The last lines of the engine's own log (`HORIZON_HOME/logs/latest.log`), written into the
     * launcher log when the activity dies. The client's startup and panic messages go there, so a
     * close that never reaches its dialog still leaves a reason the player can send.
     */
    private fun engineLogTail(): String = runCatching {
        val file = File(HorizonLauncher.home(this), "logs/latest.log")
        if (!file.isFile) return@runCatching "none"
        RandomAccessFile(file, "r").use { raf ->
            val start = (raf.length() - 4096L).coerceAtLeast(0L)
            raf.seek(start)
            val bytes = ByteArray((raf.length() - start).toInt())
            raf.readFully(bytes)
            val text = String(bytes, Charsets.UTF_8)
            text.lineSequence()
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(8)
                .joinToString(" | ")
        }
    }.getOrDefault("unreadable")

    private fun trimLabel(level: Int): String = when (level) {        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "running moderate"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "running low"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "running critical"
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "ui hidden"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "background"
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "moderate"
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "complete"
        else -> "level"
    }

    companion object {
        /** A `Bundle` of `HORIZON_*`/`LD_LIBRARY_PATH` values applied with `setenv` on creation. */
        const val EXTRA_ENV = "com.domrei.launcher.HORIZON_ENV"

        /** The `latest.log` path the launcher's log session created for this launch. */
        const val EXTRA_LOG_FILE = "com.domrei.launcher.HORIZON_LOG_FILE"

        // Horizon's own sidebar preferences, separate from the Java engine's: hiding the HUD
        // there must not leave Horizon without on-screen controls, and vice versa. The accent
        // color is shared. The controls layout store is shared too.
        private const val PREFS_APPEARANCE = "domrei_appearance"
        private const val KEY_ACCENT_ARGB = "accent_color_argb"
        private const val KEY_CONTROLS_HIDDEN = "controls_hidden"
        private const val KEY_MOUSE_MODE = "mouse_mode"
        private const val KEY_CURSOR_SPEED = "cursor_speed"
        private const val DEFAULT_CURSOR_SPEED = 100
        private const val KEY_SIDEBAR_EDGE = "sidebar_edge"
        private const val KEY_SIDEBAR_FRACTION = "sidebar_fraction"
        private const val DEFAULT_ACCENT_ARGB = 0xFF7CC4FF.toInt()
    }
}
