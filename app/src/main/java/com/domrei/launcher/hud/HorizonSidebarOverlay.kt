package com.domrei.launcher.hud

import com.domrei.gameengine.GameSidebarEdge
import com.domrei.launcher.R

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.domrei.gameengine.controls.GameControlLayoutSummary
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Dockable edges supported by [GameSidebarOverlay]'s collapsed handle and expanded panel. */
enum class GameSidebarCategory(val titleRes: Int) {
    DISPLAY(R.string.game_sidebar_category_display),
    CONTROLS(R.string.game_sidebar_category_controls),
}

/** The performance overlay Horizon draws: its `horizon-graphics.txt` value and its label. */
enum class HorizonOverlayMode(val fileValue: String, val labelRes: Int) {
    OFF("off", R.string.game_sidebar_overlay_off),
    FPS("fps", R.string.game_sidebar_overlay_fps),
    FPS_GRAPH("graph", R.string.game_sidebar_overlay_fps_graph);

    companion object {
        fun fromFileValue(value: String?): HorizonOverlayMode =
            entries.firstOrNull { it.fileValue == value } ?: OFF
    }
}

/**
 * Pure geometry, color, and FPS measurement helpers for [GameSidebarOverlay] and [GameActivity].
 */
object GameSidebarMath {
    const val PANEL_OPACITY_ALPHA_90 = 230
    private const val MIN_EDGE_FRACTION = 0.08f
    private const val MAX_EDGE_FRACTION = 0.92f
    private const val MIN_RES_SCALE = 50
    private const val MAX_RES_SCALE = 200
    private const val DEFAULT_ACCENT_ARGB = 0xFF7CC4FF.toInt()
    private const val DEFAULT_ACCENT_SECONDARY_ARGB = 0xFF429BF5.toInt()

    fun clampFraction(fraction: Float): Float =
        fraction.takeIf { it.isFinite() }?.coerceIn(MIN_EDGE_FRACTION, MAX_EDGE_FRACTION) ?: 0.5f

    fun clampResolutionScale(scale: Int): Int = scale.coerceIn(MIN_RES_SCALE, MAX_RES_SCALE)

    fun lerp(start: Float, stop: Float, fraction: Float): Float =
        start + (stop - start) * fraction

    fun nearestEdgeForPoint(
        xPx: Float,
        yPx: Float,
        containerWidthPx: Float,
        containerHeightPx: Float,
    ): Pair<GameSidebarEdge, Float> {
        val w = containerWidthPx.coerceAtLeast(1f)
        val h = containerHeightPx.coerceAtLeast(1f)
        val clampedX = xPx.coerceIn(0f, w)
        val clampedY = yPx.coerceIn(0f, h)
        val dLeft = abs(clampedX)
        val dRight = abs(w - clampedX)
        val dTop = abs(clampedY)
        val dBottom = abs(h - clampedY)
        val edge = when (minOf(dLeft, dRight, dTop, dBottom)) {
            dLeft -> GameSidebarEdge.LEFT
            dRight -> GameSidebarEdge.RIGHT
            dTop -> GameSidebarEdge.TOP
            else -> GameSidebarEdge.BOTTOM
        }
        val fraction = if (edge.isVerticalEdge) {
            clampFraction(clampedY / h)
        } else {
            clampFraction(clampedX / w)
        }
        return edge to fraction
    }

    fun computeHandleTopLeftPx(
        edge: GameSidebarEdge,
        edgeFraction: Float,
        handleWidthPx: Int,
        handleHeightPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): Pair<Int, Int> {
        val frac = clampFraction(edgeFraction)
        val maxX = (screenWidthPx - handleWidthPx).coerceAtLeast(0)
        val maxY = (screenHeightPx - handleHeightPx).coerceAtLeast(0)
        val x = when (edge) {
            GameSidebarEdge.LEFT -> 0
            GameSidebarEdge.RIGHT -> maxX
            GameSidebarEdge.TOP, GameSidebarEdge.BOTTOM ->
                (frac * screenWidthPx - handleWidthPx * 0.5f).roundToInt().coerceIn(0, maxX)
        }
        val y = when (edge) {
            GameSidebarEdge.TOP -> 0
            GameSidebarEdge.BOTTOM -> maxY
            GameSidebarEdge.LEFT, GameSidebarEdge.RIGHT ->
                (frac * screenHeightPx - handleHeightPx * 0.5f).roundToInt().coerceIn(0, maxY)
        }
        return x to y
    }

    fun computePanelTopLeftPx(
        edge: GameSidebarEdge,
        edgeFraction: Float,
        panelWidthPx: Int,
        panelHeightPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        edgeGapPx: Int,
        safeMarginPx: Int,
    ): Pair<Int, Int> {
        val frac = clampFraction(edgeFraction)
        val maxX = (screenWidthPx - panelWidthPx - safeMarginPx).coerceAtLeast(safeMarginPx)
        val maxY = (screenHeightPx - panelHeightPx - safeMarginPx).coerceAtLeast(safeMarginPx)
        val x = when (edge) {
            GameSidebarEdge.LEFT -> edgeGapPx
            GameSidebarEdge.RIGHT -> (screenWidthPx - panelWidthPx - edgeGapPx).coerceAtLeast(safeMarginPx)
            GameSidebarEdge.TOP, GameSidebarEdge.BOTTOM ->
                (frac * screenWidthPx - panelWidthPx * 0.5f).roundToInt().coerceIn(safeMarginPx, maxX)
        }
        val y = when (edge) {
            GameSidebarEdge.TOP -> edgeGapPx
            GameSidebarEdge.BOTTOM -> (screenHeightPx - panelHeightPx - edgeGapPx).coerceAtLeast(safeMarginPx)
            GameSidebarEdge.LEFT, GameSidebarEdge.RIGHT ->
                (frac * screenHeightPx - panelHeightPx * 0.5f).roundToInt().coerceIn(safeMarginPx, maxY)
        }
        return x to y
    }

    /**
     * Returns 8 per-corner radii (`TLx, TLy, TRx, TRy, BRx, BRy, BLx, BLy`) matching
     * `ControlToolboxOverlay.morphingEdgeShape`: flat outer corners against the docked edge while
     * collapsed, transitioning smoothly to uniform rounded corners when expanded.
     */
    fun computeMorphCornerRadiiPx(
        edge: GameSidebarEdge,
        outerCornerPx: Float,
        innerCornerPx: Float,
    ): FloatArray {
        val outer = outerCornerPx.coerceAtLeast(0f)
        val inner = innerCornerPx.coerceAtLeast(0f)
        return when (edge) {
            GameSidebarEdge.LEFT -> floatArrayOf(outer, outer, inner, inner, inner, inner, outer, outer)
            GameSidebarEdge.RIGHT -> floatArrayOf(inner, inner, outer, outer, outer, outer, inner, inner)
            GameSidebarEdge.TOP -> floatArrayOf(outer, outer, outer, outer, inner, inner, inner, inner)
            GameSidebarEdge.BOTTOM -> floatArrayOf(inner, inner, inner, inner, outer, outer, outer, outer)
        }
    }

    fun isOutwardSwipe(
        edge: GameSidebarEdge,
        dxPx: Float,
        dyPx: Float,
        thresholdPx: Float,
    ): Boolean = when (edge) {
        GameSidebarEdge.LEFT -> dxPx <= -thresholdPx
        GameSidebarEdge.RIGHT -> dxPx >= thresholdPx
        GameSidebarEdge.TOP -> dyPx <= -thresholdPx
        GameSidebarEdge.BOTTOM -> dyPx >= thresholdPx
    }

    /** Derives secondary accent matching `LauncherColorTokens` (`deriveSecondaryAccent`). */
    fun deriveSecondaryAccentArgb(accentArgb: Int): Int {
        if (accentArgb == DEFAULT_ACCENT_ARGB) return DEFAULT_ACCENT_SECONDARY_ARGB
        val hsv = FloatArray(3)
        Color.colorToHSV(accentArgb, hsv)
        if (hsv[1] > 0.08f) {
            hsv[0] = (hsv[0] + 348f) % 360f
            hsv[1] = (hsv[1] + 0.18f).coerceIn(0f, 1f)
            hsv[2] = (hsv[2] * 0.88f).coerceIn(0.28f, 1f)
        } else {
            hsv[2] = (hsv[2] * 0.78f).coerceIn(0.2f, 1f)
        }
        return Color.HSVToColor(hsv)
    }

    fun computeFps(frameCount: Int, elapsedNanos: Long): Int {
        if (frameCount <= 0 || elapsedNanos <= 0L) return 0
        return ((frameCount * 1_000_000_000.0) / elapsedNanos).roundToInt().coerceAtLeast(0)
    }

    /** Computes intermediate morphed panel height during launcher-style dropdown expand/collapse. */
    fun computeAnimatedDropdownPanelHeightPx(
        collapsedPanelHeightPx: Int,
        expandedPanelHeightPx: Int,
        dropdownProgress: Float,
        minHeightPx: Int,
        maxHeightPx: Int,
    ): Int {
        val p = dropdownProgress.coerceIn(0f, 1f)
        val raw = lerp(collapsedPanelHeightPx.toFloat(), expandedPanelHeightPx.toFloat(), p).roundToInt()
        val safeMax = maxHeightPx.coerceAtLeast(minHeightPx)
        return raw.coerceIn(minHeightPx, safeMax)
    }
}

/**
 * Full-screen 4-edge dockable 90%-opacity in-game sidebar rendered purely via RenderNode GPU
 * translations and canvas invalidation (zero View relayouts during morph or drag) so both
 * sidebar transitions and gameplay remain fast and smooth.
 */
@SuppressLint("ViewConstructor")
class HorizonSidebarOverlay(
    context: Context,
    private val accentColor: Int,
    initialEdge: GameSidebarEdge,
    initialEdgeFraction: Float,
    initialResolutionScale: Int,
    initialOverlayMode: HorizonOverlayMode,
    initialControlsHidden: Boolean = false,
    initialMouseMode: Boolean = false,
    initialGestureEnabled: Boolean = true,
    initialCursorSpeed: Int = 100,
    initialControlLayouts: List<GameControlLayoutSummary> = emptyList(),
    initialSelectedControlLayoutId: String = "",
    private val resolveResolutionPreview: (Int) -> Pair<Int, Int>,
    private val onEdgeCommitted: (GameSidebarEdge, Float) -> Unit,
    private val onResolutionScaleCommitted: (Int) -> Unit,
    private val onOverlayModeChanged: (HorizonOverlayMode) -> Unit,
    private val onControlsHiddenChanged: (Boolean) -> Unit = {},
    private val onMouseModeChanged: (Boolean) -> Unit = {},
    private val onGestureChanged: (Boolean) -> Unit = {},
    private val onCursorSpeedChanged: (Int) -> Unit = {},
    private val onControlLayoutSelected: (GameControlLayoutSummary) -> Unit = {},
) : FrameLayout(context) {

    var isExpanded: Boolean = false
        private set

    private var committedEdge: GameSidebarEdge = initialEdge
    private var liveEdge: GameSidebarEdge = initialEdge
    private var liveFraction: Float = GameSidebarMath.clampFraction(initialEdgeFraction)
    private var selectedCategory: GameSidebarCategory = GameSidebarCategory.DISPLAY
    private var currentResolutionScale: Int = GameSidebarMath.clampResolutionScale(initialResolutionScale)
    private var overlayMode: HorizonOverlayMode = initialOverlayMode
    private var controlsHidden: Boolean = initialControlsHidden
    private var mouseMode: Boolean = initialMouseMode
    private var gestureEnabled: Boolean = initialGestureEnabled
    private var cursorSpeed: Int = initialCursorSpeed.coerceIn(25, 200)
    private var controlLayouts: List<GameControlLayoutSummary> = initialControlLayouts
    private var selectedControlLayoutId: String = initialSelectedControlLayoutId
    private var controlsDropdownExpanded: Boolean = false
    private var overlayDropdownExpanded: Boolean = false
    private var isHoldDragging: Boolean = false

    private var morphProgress: Float = 0f
    private var holdDragProgress: Float = 0f
    private var dropdownProgress: Float = 0f
    private var morphAnimator: ValueAnimator? = null
    private var holdAnimator: ValueAnimator? = null
    private var dropdownAnimator: ValueAnimator? = null
    private var categorySwitchAnimator: ValueAnimator? = null

    private var lastReadoutScale: Int = -1
    private var lastReadoutWidth: Int = -1
    private var lastReadoutHeight: Int = -1
    private var cachedScreenW: Int = 0
    private var cachedScreenH: Int = 0
    private var cachedExpandedW: Int = 0
    private var cachedExpandedH: Int = 0
    private var dropdownCollapsedPanelH: Int = 0
    private var dropdownExpandedPanelH: Int = 0
    private var lastHitVerticalEdge: Boolean? = null

    private val outsideDismissView: View
    private val handleHitZone: FrameLayout
    private val morphContainer: MorphPanelContainer
    private val panelContentHolder: FrameLayout
    private val panelContentLayout: LinearLayout
    private val panelBodyScrollView: ScrollView
    private val displayCard: LinearLayout
    private val controlsCard: LinearLayout
    private val categoryTabsRow: LinearLayout
    private val categoryTabViews = LinkedHashMap<GameSidebarCategory, TextView>()
    private val resolutionValueView: TextView
    private val resolutionSlider: DomreiPercentSlider
    private val overlayCurrentView: TextView
    private val overlayDropdownChevronView: DropdownChevronView
    private val overlayDropdownRevealView: LinearLayout
    private val overlayDropdownListContainer: LinearLayout
    private val hideControlsSwitchControl: SwitchRowHandle
    private val mouseSwitchControl: SwitchRowHandle
    private val gestureSwitchControl: SwitchRowHandle
    private val cursorSpeedLabel: TextView
    private val controlsDropdownCurrentView: TextView
    private val controlsDropdownChevronView: DropdownChevronView
    private val controlsDropdownRevealView: LinearLayout
    private val controlsDropdownListContainer: LinearLayout

    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val secondaryAccentColor = GameSidebarMath.deriveSecondaryAccentArgb(accentColor)

    private val openInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val closeInterpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val holdInterpolator = DecelerateInterpolator()
    private val dropdownExpandInterpolator = PathInterpolator(0.22f, 1.12f, 0.36f, 1f)
    private val dropdownCollapseInterpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val chevronInterpolator = PathInterpolator(0.34f, 1.35f, 0.64f, 1f)

    private class SwitchRowHandle(
        val rowView: LinearLayout,
        val trackView: FrameLayout,
        val thumbView: View,
    )

    init {
        isClickable = false
        isFocusable = false
        clipChildren = false
        clipToPadding = false

        // Transparent tap-outside layer (toggled only when open/closed, never per-frame).
        outsideDismissView = View(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            visibility = GONE
            setOnClickListener { collapse() }
        }
        addView(outsideDismissView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Stationary hit-test / gesture-exclusion zone anchored to `committedEdge`.
        handleHitZone = object : FrameLayout(context) {
            override fun performClick(): Boolean {
                super.performClick()
                return true
            }
        }
        addView(handleHitZone, LayoutParams(dp(46), dp(88)))
        attachHandleGestures()

        // Fixed-bounds morphing GPU container (moved strictly via translationX/Y; zero requestLayout).
        morphContainer = MorphPanelContainer(context).apply {
            isClickable = false
            clipChildren = false
            clipToPadding = false
        }

        panelContentHolder = FrameLayout(context).apply {
            visibility = INVISIBLE
            alpha = 0f
        }
        panelContentLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        // Top row: Category tabs ("Display", "Controls")
        categoryTabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        GameSidebarCategory.entries.forEachIndexed { index, category ->
            val tabView = createCategoryTabView(category)
            categoryTabViews[category] = tabView
            val tabParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (index > 0) leftMargin = dp(6)
            }
            categoryTabsRow.addView(tabView, tabParams)
        }
        val categoryScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(categoryTabsRow)
        }
        panelContentLayout.addView(
            categoryScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        panelContentLayout.addView(createHairlineDivider(topMarginDp = 7, bottomMarginDp = 7))

        // Scrollable category body container holding the active category card
        val bodyContainer = FrameLayout(context)
        panelBodyScrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                bodyContainer,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }
        panelContentLayout.addView(
            panelBodyScrollView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Display category card
        displayCard = createSectionCard()

        // Option 1: Resolution Slider (50% .. 200%)
        val resHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val resTitleView = TextView(context).apply {
            setText(R.string.game_sidebar_resolution)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        resHeaderRow.addView(
            resTitleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        resolutionValueView = TextView(context).apply {
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        val fixedReadoutWidthPx = (resolutionValueView.paint.measureText("100% (3840x2160)") + dpF(6)).roundToInt()
        resHeaderRow.addView(
            resolutionValueView,
            LinearLayout.LayoutParams(fixedReadoutWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        displayCard.addView(
            resHeaderRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        resolutionSlider = DomreiPercentSlider(
            context = context,
            minValue = 50,
            maxValue = 200,
            initialValue = currentResolutionScale,
            accentColor = accentColor,
            secondaryAccentColor = secondaryAccentColor,
            onValueChanged = { scale ->
                currentResolutionScale = scale
                updateResolutionReadout()
            },
            onValueCommitted = { scale ->
                currentResolutionScale = scale
                updateResolutionReadout()
                onResolutionScaleCommitted(scale)
            },
        )
        displayCard.addView(
            resolutionSlider,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36),
            ).apply {
                topMargin = dp(2)
            },
        )

        displayCard.addView(createHairlineDivider(topMarginDp = 4, bottomMarginDp = 7))

        // Option 2: Performance overlay (Off, FPS, FPS + Graph), an inline dropdown styled and
        // animated like the controls-layout dropdown below (not a floating popup).
        val overlayTrigger = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(2))
            setOnClickListener { toggleOverlayDropdown(!overlayDropdownExpanded) }
        }
        val overlayLabelCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val overlayTitle = TextView(context).apply {
            setText(R.string.game_sidebar_performance_overlay)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        overlayLabelCol.addView(overlayTitle)
        overlayCurrentView = TextView(context).apply {
            text = context.getString(overlayMode.labelRes)
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        overlayLabelCol.addView(
            overlayCurrentView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(2)
            },
        )
        overlayTrigger.addView(
            overlayLabelCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        overlayDropdownChevronView = DropdownChevronView(context)
        overlayTrigger.addView(
            overlayDropdownChevronView,
            LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                leftMargin = dp(8)
            },
        )
        displayCard.addView(
            overlayTrigger,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Expanded content block: 1dp borderSubtle divider + 8dp spacer + option list.
        overlayDropdownListContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        overlayDropdownRevealView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            addView(createHairlineDivider(topMarginDp = 10, bottomMarginDp = 8))
            addView(
                overlayDropdownListContainer,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        displayCard.addView(
            overlayDropdownRevealView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        bodyContainer.addView(
            displayCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        // Controls category card
        controlsCard = createSectionCard().apply {
            visibility = GONE
        }

        // Option 1: Hide Control Layout Switch row
        hideControlsSwitchControl = createSwitchRow(titleRes = R.string.game_sidebar_hide_controls) {
            controlsHidden = !controlsHidden
            refreshSwitchVisuals(hideControlsSwitchControl, controlsHidden, animate = true)
            onControlsHiddenChanged(controlsHidden)
        }
        controlsCard.addView(
            hideControlsSwitchControl.rowView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        controlsCard.addView(createHairlineDivider(topMarginDp = 7, bottomMarginDp = 7))

        // Option 1b: A visible pointer, moved by dragging, clicking where it is.
        mouseSwitchControl = createSwitchRow(titleRes = R.string.game_sidebar_mouse) {
            mouseMode = !mouseMode
            refreshSwitchVisuals(mouseSwitchControl, mouseMode, animate = true)
            onMouseModeChanged(mouseMode)
        }
        controlsCard.addView(
            mouseSwitchControl.rowView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        controlsCard.addView(createHairlineDivider(topMarginDp = 7, bottomMarginDp = 7))

        // Option 1c: Dynamic gestures over the world (tap places/attacks, hold breaks/uses), as
        // Minecraft Bedrock does. The client owns the timing and the target.
        gestureSwitchControl = createSwitchRow(titleRes = R.string.game_sidebar_dynamic_gestures) {
            gestureEnabled = !gestureEnabled
            refreshSwitchVisuals(gestureSwitchControl, gestureEnabled, animate = true)
            onGestureChanged(gestureEnabled)
        }
        controlsCard.addView(
            gestureSwitchControl.rowView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val speedRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        val speedHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val speedTitle = TextView(context).apply {
            setText(R.string.game_sidebar_cursor_speed)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        cursorSpeedLabel = TextView(context).apply {
            text = "$cursorSpeed%"
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
        }
        speedHeader.addView(
            speedTitle,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        speedHeader.addView(cursorSpeedLabel)
        val speedSlider = DomreiPercentSlider(
            context = context,
            minValue = 25,
            maxValue = 200,
            initialValue = cursorSpeed,
            accentColor = accentColor,
            secondaryAccentColor = secondaryAccentColor,
            onValueChanged = { value ->
                cursorSpeed = value.coerceIn(25, 200)
                cursorSpeedLabel.text = "$cursorSpeed%"
            },
            onValueCommitted = { value ->
                cursorSpeed = value.coerceIn(25, 200)
                cursorSpeedLabel.text = "$cursorSpeed%"
                onCursorSpeedChanged(cursorSpeed)
            },
        )
        speedRow.addView(
            speedHeader,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        speedRow.addView(
            speedSlider,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)).apply {
                topMargin = dp(2)
            },
        )
        controlsCard.addView(speedRow)
        controlsCard.addView(createHairlineDivider(topMarginDp = 4, bottomMarginDp = 7))

        // Option 2: Dropdown Controls Layout selection (styled & animated like DomreiDropdownCard)
        val dropdownTrigger = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                toggleControlsDropdown(!controlsDropdownExpanded)
            }
        }
        val dropdownLabelCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val dropdownTitleView = TextView(context).apply {
            setText(R.string.game_sidebar_controls_layout)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        dropdownLabelCol.addView(dropdownTitleView)

        controlsDropdownCurrentView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        dropdownLabelCol.addView(
            controlsDropdownCurrentView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(2)
            },
        )
        dropdownTrigger.addView(
            dropdownLabelCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )

        controlsDropdownChevronView = DropdownChevronView(context)
        dropdownTrigger.addView(
            controlsDropdownChevronView,
            LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                leftMargin = dp(8)
            },
        )
        controlsCard.addView(
            dropdownTrigger,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Expanded content block: 1dp borderSubtle divider + 8dp spacer + DomreiDropdownOption list
        controlsDropdownListContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        controlsDropdownRevealView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            addView(createHairlineDivider(topMarginDp = 10, bottomMarginDp = 8))
            addView(
                controlsDropdownListContainer,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        controlsCard.addView(
            controlsDropdownRevealView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        bodyContainer.addView(
            controlsCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        panelContentHolder.addView(
            panelContentLayout,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        morphContainer.addView(
            panelContentHolder,
            LayoutParams(dp(420), LayoutParams.WRAP_CONTENT),
        )
        addView(morphContainer, LayoutParams(dp(420), LayoutParams.WRAP_CONTENT))

        refreshCategoryTabs()
        updateResolutionReadout()
        refreshSwitchVisuals(hideControlsSwitchControl, controlsHidden, animate = false)
        refreshSwitchVisuals(mouseSwitchControl, mouseMode, animate = false)
        refreshSwitchVisuals(gestureSwitchControl, gestureEnabled, animate = false)
        refreshControlsDropdownUi(animateChevron = false)
        refreshOverlayDropdownUi(animateChevron = false)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screenW = MeasureSpec.getSize(widthMeasureSpec)
        val screenH = MeasureSpec.getSize(heightMeasureSpec)
        if (screenW > 0 && screenH > 0) {
            updateCachedBoundsIfNeeded(screenW, screenH)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            updateHandleHitZonePosition(w, h)
            applyMorphFrame()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        morphAnimator?.cancel()
        holdAnimator?.cancel()
        dropdownAnimator?.cancel()
        categorySwitchAnimator?.cancel()
    }

    /** Expands the sidebar cleanly via the editor's morph curve without triggering layout passes. */
    fun expand() {
        if (isExpanded) return
        isExpanded = true
        updateResolutionReadout()
        outsideDismissView.visibility = VISIBLE
        morphContainer.isClickable = true
        animateMorph(targetProgress = 1f)
    }

    /** Collapses the expanded sidebar back onto its docked edge handle without triggering layout passes. */
    fun collapse() {
        if (!isExpanded && morphProgress <= 0f) return
        isExpanded = false
        outsideDismissView.visibility = GONE
        morphContainer.isClickable = false
        animateMorph(targetProgress = 0f)
    }

    /** Updates available control layouts & active selection from store cleanly. */
    fun updateControlLayouts(layouts: List<GameControlLayoutSummary>, selectedLayoutId: String) {
        if (controlLayouts == layouts && selectedControlLayoutId == selectedLayoutId) {
            return
        }
        controlLayouts = layouts
        selectedControlLayoutId = selectedLayoutId
        refreshControlsDropdownUi(animateChevron = false)
        if (cachedScreenW > 0 && cachedScreenH > 0 && selectedCategory == GameSidebarCategory.CONTROLS) {
            refreshExpandedBoundsAndRelayoutPanel()
        }
    }

    /** Syncs the resolution slider and readout when external preferences change. */
    fun updateResolutionScale(scale: Int) {
        val clamped = GameSidebarMath.clampResolutionScale(scale)
        currentResolutionScale = clamped
        resolutionSlider.setValue(clamped)
        updateResolutionReadout()
    }

    /** Refreshes displayed resolution pixel readout after layout or scale updates without relayouts. */
    fun updateResolutionReadout() {
        val (w, h) = resolveResolutionPreview(currentResolutionScale)
        if (currentResolutionScale == lastReadoutScale && w == lastReadoutWidth && h == lastReadoutHeight) {
            return
        }
        lastReadoutScale = currentResolutionScale
        lastReadoutWidth = w
        lastReadoutHeight = h
        resolutionValueView.text = context.getString(
            R.string.game_sidebar_resolution_value,
            currentResolutionScale,
            w,
            h,
        )
    }

    private fun updateCachedBoundsIfNeeded(screenW: Int, screenH: Int, forceRemeasure: Boolean = false) {
        if (!forceRemeasure && screenW == cachedScreenW && screenH == cachedScreenH && cachedExpandedW > 0 && cachedExpandedH > 0) {
            return
        }
        cachedScreenW = screenW
        cachedScreenH = screenH
        val targetWidth = min(dp(420), (screenW - dp(24)).coerceAtLeast(dp(220)))
        val maxPanelH = (screenH - dp(20)).coerceAtLeast(dp(120))
        val widthSpec = MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(maxPanelH, MeasureSpec.AT_MOST)
        panelContentLayout.measure(widthSpec, heightSpec)
        val measuredH = panelContentLayout.measuredHeight.coerceIn(dp(110), maxPanelH)

        cachedExpandedW = targetWidth
        cachedExpandedH = measuredH

        val contentLp = panelContentHolder.layoutParams as LayoutParams
        if (contentLp.width != targetWidth || contentLp.height != measuredH) {
            contentLp.width = targetWidth
            contentLp.height = measuredH
            panelContentHolder.layoutParams = contentLp
        }
        val morphLp = morphContainer.layoutParams as LayoutParams
        if (morphLp.width != targetWidth || morphLp.height != measuredH) {
            morphLp.width = targetWidth
            morphLp.height = measuredH
            morphContainer.layoutParams = morphLp
        }
        syncHitZoneDimensionsIfAxisChanged()
    }

    private fun refreshExpandedBoundsAndRelayoutPanel() {
        val screenW = width.takeIf { it > 0 } ?: cachedScreenW
        val screenH = height.takeIf { it > 0 } ?: cachedScreenH
        if (screenW <= 0 || screenH <= 0) return
        updateCachedBoundsIfNeeded(screenW, screenH, forceRemeasure = true)
        applyMorphFrame()
    }

    private fun syncHitZoneDimensionsIfAxisChanged() {
        val vertical = committedEdge.isVerticalEdge
        if (lastHitVerticalEdge == vertical) return
        lastHitVerticalEdge = vertical
        val hitW = if (vertical) dp(46) else dp(88)
        val hitH = if (vertical) dp(88) else dp(46)
        val hitLp = handleHitZone.layoutParams as LayoutParams
        hitLp.width = hitW
        hitLp.height = hitH
        handleHitZone.layoutParams = hitLp
    }

    private fun animateMorph(targetProgress: Float) {
        val opening = targetProgress >= 0.5f
        morphAnimator?.cancel()
        panelContentHolder.setLayerType(LAYER_TYPE_HARDWARE, null)
        morphAnimator = ValueAnimator.ofFloat(morphProgress, targetProgress).apply {
            duration = if (opening) 240L else 180L
            interpolator = if (opening) openInterpolator else closeInterpolator
            addUpdateListener { anim ->
                morphProgress = anim.animatedValue as Float
                applyMorphFrame()
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        panelContentHolder.setLayerType(LAYER_TYPE_NONE, null)
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        panelContentHolder.setLayerType(LAYER_TYPE_NONE, null)
                    }
                },
            )
            start()
        }
    }

    private fun animateHoldDragState(dragging: Boolean) {
        isHoldDragging = dragging
        holdAnimator?.cancel()
        holdAnimator = ValueAnimator.ofFloat(holdDragProgress, if (dragging) 1f else 0f).apply {
            duration = 110L
            interpolator = holdInterpolator
            addUpdateListener { anim ->
                holdDragProgress = anim.animatedValue as Float
                applyMorphFrame()
            }
            start()
        }
    }

    private fun createSectionCard(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                // Matches DomreiCard / DomreiDropdownCard (surfaceCard + borderDefault + 8dp container corners)
                setColor(Color.argb(20, 255, 255, 255))
                cornerRadius = dpF(8)
                setStroke(dp(1).coerceAtLeast(1), Color.argb(41, 255, 255, 255))
            }
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
    }

    private fun createSwitchRow(titleRes: Int, onClick: () -> Unit): SwitchRowHandle {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
            setOnClickListener { onClick() }
        }
        val titleView = TextView(context).apply {
            setText(titleRes)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        row.addView(
            titleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val thumb = View(context)
        val track = FrameLayout(context).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(
                thumb,
                LayoutParams(dp(16), dp(16), Gravity.CENTER_VERTICAL or Gravity.START),
            )
        }
        row.addView(track, LinearLayout.LayoutParams(dp(44), dp(24)))
        return SwitchRowHandle(rowView = row, trackView = track, thumbView = thumb)
    }

    private fun createCategoryTabView(category: GameSidebarCategory): TextView {
        return TextView(context).apply {
            setText(category.titleRes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                switchToCategory(category)
            }
        }
    }

    private fun cardForCategory(category: GameSidebarCategory): LinearLayout = when (category) {
        GameSidebarCategory.DISPLAY -> displayCard
        GameSidebarCategory.CONTROLS -> controlsCard
    }

    private fun switchToCategory(targetCategory: GameSidebarCategory) {
        if (selectedCategory == targetCategory) return
        val previousCategory = selectedCategory
        selectedCategory = targetCategory

        dropdownAnimator?.cancel()
        categorySwitchAnimator?.cancel()
        // Only one card is visible at a time, and only its dropdown can be open.
        dropdownProgress = if (controlsDropdownExpanded || overlayDropdownExpanded) 1f else 0f
        controlsDropdownRevealView.visibility = if (controlsDropdownExpanded) VISIBLE else GONE
        controlsDropdownRevealView.alpha = if (controlsDropdownExpanded) 1f else 0f
        controlsDropdownRevealView.translationY = 0f
        overlayDropdownRevealView.visibility = if (overlayDropdownExpanded) VISIBLE else GONE
        overlayDropdownRevealView.alpha = if (overlayDropdownExpanded) 1f else 0f
        overlayDropdownRevealView.translationY = 0f

        refreshCategoryTabStyles()

        val prevCard = cardForCategory(previousCategory)
        val nextCard = cardForCategory(targetCategory)

        val screenW = width.takeIf { it > 0 } ?: cachedScreenW
        val screenH = height.takeIf { it > 0 } ?: cachedScreenH
        if (!isExpanded || morphProgress <= 0.01f || screenW <= 0 || screenH <= 0) {
            refreshCategoryTabs()
            refreshExpandedBoundsAndRelayoutPanel()
            return
        }

        val targetWidth = min(dp(420), (screenW - dp(24)).coerceAtLeast(dp(220)))
        val minPanelH = dp(110)
        val maxPanelH = (screenH - dp(20)).coerceAtLeast(dp(120))
        val widthSpec = MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(maxPanelH, MeasureSpec.AT_MOST)

        val startPanelH = cachedExpandedH.coerceIn(minPanelH, maxPanelH)
        prevCard.visibility = GONE
        nextCard.visibility = VISIBLE
        panelContentLayout.measure(widthSpec, heightSpec)
        val targetPanelH = panelContentLayout.measuredHeight.coerceIn(minPanelH, maxPanelH)

        if (startPanelH == targetPanelH) {
            prevCard.alpha = 1f
            prevCard.translationX = 0f
            nextCard.alpha = 1f
            nextCard.translationX = 0f
            refreshExpandedBoundsAndRelayoutPanel()
            return
        }

        val maxAnimH = maxOf(startPanelH, targetPanelH)
        cachedExpandedW = targetWidth
        val contentLp = panelContentHolder.layoutParams as LayoutParams
        if (contentLp.width != targetWidth || contentLp.height != maxAnimH) {
            contentLp.width = targetWidth
            contentLp.height = maxAnimH
            panelContentHolder.layoutParams = contentLp
        }
        val morphLp = morphContainer.layoutParams as LayoutParams
        if (morphLp.width != targetWidth || morphLp.height != maxAnimH) {
            morphLp.width = targetWidth
            morphLp.height = maxAnimH
            morphContainer.layoutParams = morphLp
        }

        prevCard.visibility = VISIBLE
        nextCard.visibility = VISIBLE
        prevCard.alpha = 1f
        nextCard.alpha = 0f
        prevCard.setLayerType(LAYER_TYPE_HARDWARE, null)
        nextCard.setLayerType(LAYER_TYPE_HARDWARE, null)

        val forward = targetCategory.ordinal > previousCategory.ordinal
        val slidePx = dpF(8)
        categorySwitchAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = openInterpolator
            addUpdateListener { anim ->
                val p = (anim.animatedValue as Float).coerceIn(0f, 1f)
                prevCard.alpha = (1f - p * 1.9f).coerceIn(0f, 1f)
                prevCard.translationX = (if (forward) -slidePx else slidePx) * p
                nextCard.alpha = ((p - 0.12f) / 0.72f).coerceIn(0f, 1f)
                nextCard.translationX = (if (forward) slidePx else -slidePx) * (1f - p)
                cachedExpandedH = GameSidebarMath.computeAnimatedDropdownPanelHeightPx(
                    collapsedPanelHeightPx = startPanelH,
                    expandedPanelHeightPx = targetPanelH,
                    dropdownProgress = p,
                    minHeightPx = minPanelH,
                    maxHeightPx = maxPanelH,
                )
                applyMorphFrame()
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        prevCard.setLayerType(LAYER_TYPE_NONE, null)
                        nextCard.setLayerType(LAYER_TYPE_NONE, null)
                        prevCard.visibility = GONE
                        prevCard.alpha = 1f
                        prevCard.translationX = 0f
                        nextCard.alpha = 1f
                        nextCard.translationX = 0f
                        panelBodyScrollView.scrollTo(0, 0)
                        updateCachedBoundsIfNeeded(screenW, screenH, forceRemeasure = true)
                        applyMorphFrame()
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        prevCard.setLayerType(LAYER_TYPE_NONE, null)
                        nextCard.setLayerType(LAYER_TYPE_NONE, null)
                        prevCard.alpha = 1f
                        prevCard.translationX = 0f
                        nextCard.alpha = 1f
                        nextCard.translationX = 0f
                        refreshCategoryTabs()
                    }
                },
            )
            start()
        }
    }

    private fun refreshCategoryTabStyles() {
        categoryTabViews.forEach { (category, view) ->
            val selected = category == selectedCategory
            view.setTextColor(if (selected) accentColor else Color.WHITE)
            view.background = GradientDrawable().apply {
                setColor(
                    if (selected) {
                        withAlpha(accentColor, 0.22f)
                    } else {
                        Color.argb(20, 255, 255, 255)
                    },
                )
                cornerRadius = dpF(6)
                setStroke(
                    dp(1).coerceAtLeast(1),
                    if (selected) {
                        withAlpha(accentColor, 0.55f)
                    } else {
                        Color.argb(72, 255, 255, 255)
                    },
                )
            }
        }
    }

    private fun refreshCategoryTabs() {
        displayCard.visibility = if (selectedCategory == GameSidebarCategory.DISPLAY) VISIBLE else GONE
        controlsCard.visibility = if (selectedCategory == GameSidebarCategory.CONTROLS) VISIBLE else GONE
        refreshCategoryTabStyles()
    }

    private fun updateCurrentLayoutLabel(activeLayout: GameControlLayoutSummary?) {
        val activeName = activeLayout?.name ?: context.getString(R.string.game_sidebar_controls_none)
        val fullCurrentText = context.getString(R.string.game_sidebar_controls_current, activeName)
        val currentSpannable = SpannableStringBuilder(fullCurrentText)
        val nameStart = fullCurrentText.lastIndexOf(activeName)
        if (nameStart >= 0) {
            val nameEnd = nameStart + activeName.length
            val nameColor = if (activeLayout != null) accentColor else Color.argb(175, 255, 255, 255)
            currentSpannable.setSpan(
                ForegroundColorSpan(nameColor),
                nameStart,
                nameEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            currentSpannable.setSpan(
                StyleSpan(Typeface.BOLD),
                nameStart,
                nameEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        controlsDropdownCurrentView.setTextColor(Color.WHITE)
        controlsDropdownCurrentView.text = currentSpannable
    }

    private fun refreshControlsDropdownUi(animateChevron: Boolean) {
        val activeLayout = controlLayouts.firstOrNull { it.id == selectedControlLayoutId }
            ?: controlLayouts.firstOrNull()
        if (activeLayout != null && activeLayout.id != selectedControlLayoutId) {
            selectedControlLayoutId = activeLayout.id
        }
        updateCurrentLayoutLabel(activeLayout)

        val targetRotation = if (controlsDropdownExpanded) 180f else 0f
        controlsDropdownChevronView.animate().cancel()
        if (animateChevron) {
            controlsDropdownChevronView.animate()
                .rotation(targetRotation)
                .setDuration(220L)
                .setInterpolator(chevronInterpolator)
                .start()
        } else {
            controlsDropdownChevronView.rotation = targetRotation
        }

        if (dropdownAnimator?.isRunning != true) {
            dropdownProgress = if (controlsDropdownExpanded) 1f else 0f
            controlsDropdownRevealView.visibility = if (controlsDropdownExpanded) VISIBLE else GONE
            controlsDropdownRevealView.alpha = dropdownProgress
            controlsDropdownRevealView.translationY = 0f
        }
        rebuildControlsDropdownItems()
    }

    private fun refreshOverlayDropdownUi(animateChevron: Boolean) {
        val targetRotation = if (overlayDropdownExpanded) 180f else 0f
        overlayDropdownChevronView.animate().cancel()
        if (animateChevron) {
            overlayDropdownChevronView.animate()
                .rotation(targetRotation)
                .setDuration(220L)
                .setInterpolator(chevronInterpolator)
                .start()
        } else {
            overlayDropdownChevronView.rotation = targetRotation
        }

        if (dropdownAnimator?.isRunning != true) {
            overlayDropdownRevealView.visibility = if (overlayDropdownExpanded) VISIBLE else GONE
            overlayDropdownRevealView.alpha = if (overlayDropdownExpanded) 1f else 0f
            overlayDropdownRevealView.translationY = 0f
        }
        rebuildOverlayDropdownItems()
    }

    private fun toggleControlsDropdown(expand: Boolean) {
        if (controlsDropdownExpanded == expand && dropdownAnimator?.isRunning != true) return
        controlsDropdownExpanded = expand
        if (expand) {
            overlayDropdownExpanded = false
            overlayDropdownRevealView.visibility = GONE
            overlayDropdownRevealView.alpha = 0f
        }
        runDropdownAnimation(expand, controlsDropdownRevealView, controlsDropdownChevronView)
    }

    private fun toggleOverlayDropdown(expand: Boolean) {
        if (overlayDropdownExpanded == expand && dropdownAnimator?.isRunning != true) return
        overlayDropdownExpanded = expand
        if (expand) {
            controlsDropdownExpanded = false
            controlsDropdownRevealView.visibility = GONE
            controlsDropdownRevealView.alpha = 0f
        }
        runDropdownAnimation(expand, overlayDropdownRevealView, overlayDropdownChevronView)
    }

    /** Expands or collapses [reveal] in its card and grows the panel to fit it. */
    private fun runDropdownAnimation(
        expand: Boolean,
        reveal: LinearLayout,
        chevron: DropdownChevronView,
    ) {
        chevron.animate().cancel()
        chevron.animate()
            .rotation(if (expand) 180f else 0f)
            .setDuration(220L)
            .setInterpolator(chevronInterpolator)
            .start()

        val screenW = width.takeIf { it > 0 } ?: cachedScreenW
        val screenH = height.takeIf { it > 0 } ?: cachedScreenH
        if (screenW <= 0 || screenH <= 0) {
            reveal.visibility = if (expand) VISIBLE else GONE
            reveal.alpha = if (expand) 1f else 0f
            reveal.translationY = 0f
            refreshExpandedBoundsAndRelayoutPanel()
            return
        }

        val targetWidth = min(dp(420), (screenW - dp(24)).coerceAtLeast(dp(220)))
        val minPanelH = dp(110)
        val maxPanelH = (screenH - dp(20)).coerceAtLeast(dp(120))
        val widthSpec = MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(maxPanelH, MeasureSpec.AT_MOST)

        // Measure both collapsed and expanded heights once up front, then interpolate clipped height
        // on Canvas during the animation with zero per-frame requestLayout passes.
        reveal.visibility = GONE
        panelContentLayout.measure(widthSpec, heightSpec)
        dropdownCollapsedPanelH = panelContentLayout.measuredHeight.coerceIn(minPanelH, maxPanelH)

        reveal.visibility = VISIBLE
        panelContentLayout.measure(widthSpec, heightSpec)
        dropdownExpandedPanelH = panelContentLayout.measuredHeight.coerceIn(minPanelH, maxPanelH)

        cachedExpandedW = targetWidth
        val contentLp = panelContentHolder.layoutParams as LayoutParams
        if (contentLp.width != targetWidth || contentLp.height != dropdownExpandedPanelH) {
            contentLp.width = targetWidth
            contentLp.height = dropdownExpandedPanelH
            panelContentHolder.layoutParams = contentLp
        }
        val morphLp = morphContainer.layoutParams as LayoutParams
        if (morphLp.width != targetWidth || morphLp.height != dropdownExpandedPanelH) {
            morphLp.width = targetWidth
            morphLp.height = dropdownExpandedPanelH
            morphContainer.layoutParams = morphLp
        }

        dropdownAnimator?.cancel()
        val startProgress = dropdownProgress
        val endProgress = if (expand) 1f else 0f
        val distance = abs(endProgress - startProgress).coerceIn(0.15f, 1f)
        reveal.setLayerType(LAYER_TYPE_HARDWARE, null)
        dropdownAnimator = ValueAnimator.ofFloat(startProgress, endProgress).apply {
            duration = ((if (expand) 260L else 180L) * distance).roundToInt().toLong()
            interpolator = if (expand) dropdownExpandInterpolator else dropdownCollapseInterpolator
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                dropdownProgress = p
                val alphaFrac = if (expand) {
                    ((p - 0.08f) / 0.68f).coerceIn(0f, 1f)
                } else {
                    (p / 0.78f).coerceIn(0f, 1f)
                }
                reveal.alpha = alphaFrac
                reveal.translationY = -dpF(6) * (1f - p.coerceIn(0f, 1f))
                cachedExpandedH = GameSidebarMath.computeAnimatedDropdownPanelHeightPx(
                    collapsedPanelHeightPx = dropdownCollapsedPanelH,
                    expandedPanelHeightPx = dropdownExpandedPanelH,
                    dropdownProgress = p,
                    minHeightPx = minPanelH,
                    maxHeightPx = maxPanelH,
                )
                applyMorphFrame()
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        reveal.setLayerType(LAYER_TYPE_NONE, null)
                        reveal.translationY = 0f
                        dropdownProgress = endProgress
                        if (!expand) {
                            panelBodyScrollView.scrollTo(0, 0)
                            reveal.visibility = GONE
                            reveal.alpha = 0f
                            updateCachedBoundsIfNeeded(screenW, screenH, forceRemeasure = true)
                            applyMorphFrame()
                        } else {
                            reveal.alpha = 1f
                            cachedExpandedH = dropdownExpandedPanelH
                            applyMorphFrame()
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        reveal.setLayerType(LAYER_TYPE_NONE, null)
                    }
                },
            )
            start()
        }
    }

    private fun rebuildControlsDropdownItems() {
        controlsDropdownListContainer.removeAllViews()
        if (controlLayouts.isEmpty()) {
            controlsDropdownListContainer.addView(createDropdownEmptyLabel())
            return
        }

        controlLayouts.forEachIndexed { index, layout ->
            val selected = layout.id == selectedControlLayoutId
            val itemRow = createDropdownOptionRow(layout.name, selected) {
                selectedControlLayoutId = layout.id
                rebuildControlsDropdownItems()
                updateCurrentLayoutLabel(layout)
                toggleControlsDropdown(expand = false)
                onControlLayoutSelected(layout)
            }
            controlsDropdownListContainer.addView(itemRow, dropdownRowParams(index))
        }
    }

    private fun rebuildOverlayDropdownItems() {
        overlayDropdownListContainer.removeAllViews()
        HorizonOverlayMode.entries.forEachIndexed { index, mode ->
            val selected = mode == overlayMode
            val itemRow = createDropdownOptionRow(context.getString(mode.labelRes), selected) {
                setOverlayMode(mode)
                rebuildOverlayDropdownItems()
                toggleOverlayDropdown(expand = false)
            }
            overlayDropdownListContainer.addView(itemRow, dropdownRowParams(index))
        }
    }

    private fun createDropdownEmptyLabel(): TextView = TextView(context).apply {
        setText(R.string.game_sidebar_controls_empty)
        setTextColor(Color.argb(175, 255, 255, 255))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setPadding(dp(10), dp(9), dp(10), dp(9))
    }

    private fun dropdownRowParams(index: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            if (index > 0) topMargin = dp(2)
        }

    /** One option row, styled like `DomreiDropdownOption` (shared by both dropdowns). */
    private fun createDropdownOptionRow(
        label: String,
        selected: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        setTextColor(if (selected) accentColor else Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(10), dp(9), dp(10), dp(9))
        // Matches DomreiDropdownOption: 6dp control radius, surfaceCardSelected fill when active,
        // transparent background when unselected, no border.
        background = GradientDrawable().apply {
            setColor(if (selected) Color.argb(56, 255, 255, 255) else Color.TRANSPARENT)
            cornerRadius = dpF(6)
        }
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(80L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
            }
            false
        }
        setOnClickListener { onClick() }
    }

    private fun setOverlayMode(mode: HorizonOverlayMode) {
        if (overlayMode == mode) return
        overlayMode = mode
        overlayCurrentView.text = context.getString(mode.labelRes)
        onOverlayModeChanged(mode)
    }

    private fun refreshSwitchVisuals(control: SwitchRowHandle, checked: Boolean, animate: Boolean) {
        val onBg = Color.argb(56, 255, 255, 255)
        val offBg = Color.argb(31, 255, 255, 255)
        val onBorder = withAlpha(accentColor, 0.75f)
        val offBorder = Color.argb(52, 255, 255, 255)
        control.trackView.background = GradientDrawable().apply {
            setColor(if (checked) onBg else offBg)
            cornerRadius = dpF(6)
            setStroke(dp(1).coerceAtLeast(1), if (checked) onBorder else offBorder)
        }
        control.thumbView.background = GradientDrawable().apply {
            setColor(if (checked) accentColor else Color.argb(230, 255, 255, 255))
            cornerRadius = dpF(4)
        }
        val targetTranslation = if (checked) dpF(20) else 0f
        control.thumbView.animate().cancel()
        if (animate) {
            control.thumbView.animate()
                .translationX(targetTranslation)
                .setDuration(160L)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .start()
        } else {
            control.thumbView.translationX = targetTranslation
        }
    }

    private fun createHairlineDivider(topMarginDp: Int, bottomMarginDp: Int): View {
        return View(context).apply {
            setBackgroundColor(Color.argb(36, 255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1).coerceAtLeast(1),
            ).apply {
                topMargin = dp(topMarginDp)
                bottomMargin = dp(bottomMarginDp)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachHandleGestures() {
        var downRawX = 0f
        var downRawY = 0f
        var downEdge = liveEdge
        var longPressed = false
        var overlayOriginX = 0
        var overlayOriginY = 0
        val loc = IntArray(2)
        val longPressRunnable = Runnable {
            longPressed = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            animateHoldDragState(true)
        }

        handleHitZone.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (isExpanded) return@setOnTouchListener false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downEdge = committedEdge
                    longPressed = false
                    getLocationOnScreen(loc)
                    overlayOriginX = loc[0]
                    overlayOriginY = loc[1]
                    mainHandler.postDelayed(longPressRunnable, 220L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!longPressed && abs(dx) + abs(dy) > touchSlopPx) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        val inwardOpen = when (downEdge) {
                            GameSidebarEdge.LEFT -> dx > dp(12)
                            GameSidebarEdge.RIGHT -> dx < -dp(12)
                            GameSidebarEdge.TOP -> dy > dp(12)
                            GameSidebarEdge.BOTTOM -> dy < -dp(12)
                        }
                        if (inwardOpen) {
                            expand()
                        }
                    } else if (longPressed && width > 0 && height > 0) {
                        val localX = event.rawX - overlayOriginX
                        val localY = event.rawY - overlayOriginY
                        val (nextEdge, nextFrac) = GameSidebarMath.nearestEdgeForPoint(
                            xPx = localX,
                            yPx = localY,
                            containerWidthPx = width.toFloat(),
                            containerHeightPx = height.toFloat(),
                        )
                        if (nextEdge != liveEdge || abs(nextFrac - liveFraction) > 0.002f) {
                            liveEdge = nextEdge
                            liveFraction = nextFrac
                            applyMorphFrame()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (longPressed) {
                        committedEdge = liveEdge
                        animateHoldDragState(false)
                        if (lastHitVerticalEdge != committedEdge.isVerticalEdge) {
                            syncHitZoneDimensionsIfAxisChanged()
                        }
                        updateHandleHitZonePosition(width, height)
                        applyMorphFrame()
                        onEdgeCommitted(committedEdge, liveFraction)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val dist = abs(event.rawX - downRawX) + abs(event.rawY - downRawY)
                        if (dist <= touchSlopPx * 1.5f) {
                            view.performClick()
                            expand()
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun applyMorphFrame() {
        val screenW = width
        val screenH = height
        if (screenW <= 0 || screenH <= 0 || cachedExpandedW <= 0 || cachedExpandedH <= 0) return

        val vertical = liveEdge.isVerticalEdge
        val handleW = if (vertical) {
            GameSidebarMath.lerp(dpF(10), dpF(14), holdDragProgress)
        } else {
            GameSidebarMath.lerp(dpF(56), dpF(68), holdDragProgress)
        }
        val handleH = if (vertical) {
            GameSidebarMath.lerp(dpF(56), dpF(68), holdDragProgress)
        } else {
            GameSidebarMath.lerp(dpF(10), dpF(14), holdDragProgress)
        }

        val (closedX, closedY) = GameSidebarMath.computeHandleTopLeftPx(
            edge = liveEdge,
            edgeFraction = liveFraction,
            handleWidthPx = handleW.roundToInt(),
            handleHeightPx = handleH.roundToInt(),
            screenWidthPx = screenW,
            screenHeightPx = screenH,
        )
        val (expandedX, expandedY) = GameSidebarMath.computePanelTopLeftPx(
            edge = liveEdge,
            edgeFraction = liveFraction,
            panelWidthPx = cachedExpandedW,
            panelHeightPx = cachedExpandedH,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            edgeGapPx = dp(12),
            safeMarginPx = dp(10),
        )

        val p = morphProgress.coerceIn(0f, 1f)
        val morphW = GameSidebarMath.lerp(handleW, cachedExpandedW.toFloat(), p)
        val morphH = GameSidebarMath.lerp(handleH, cachedExpandedH.toFloat(), p)
        val morphX = GameSidebarMath.lerp(closedX.toFloat(), expandedX.toFloat(), p)
        val morphY = GameSidebarMath.lerp(closedY.toFloat(), expandedY.toFloat(), p)

        // Pure GPU translation + canvas update: ZERO requestLayout() or View tree remeasure.
        morphContainer.translationX = morphX
        morphContainer.translationY = morphY

        val outerCornerPx = GameSidebarMath.lerp(0f, dpF(18), p)
        val innerCornerPx = GameSidebarMath.lerp(dpF(8), dpF(18), p)
        val grabAlpha = (1f - p * 3.4f).coerceIn(0f, 1f)
        val barW = if (vertical) {
            GameSidebarMath.lerp(dpF(3), dpF(4), holdDragProgress)
        } else {
            GameSidebarMath.lerp(dpF(28), dpF(36), holdDragProgress)
        }
        val barH = if (vertical) {
            GameSidebarMath.lerp(dpF(28), dpF(36), holdDragProgress)
        } else {
            GameSidebarMath.lerp(dpF(3), dpF(4), holdDragProgress)
        }

        morphContainer.updateMorphVisuals(
            morphW = morphW,
            morphH = morphH,
            radii = GameSidebarMath.computeMorphCornerRadiiPx(liveEdge, outerCornerPx, innerCornerPx),
            holdDragging = isHoldDragging,
            expandedVisual = p > 0.35f,
            grabAlpha = grabAlpha * if (isHoldDragging) 1f else 0.85f,
            grabW = barW,
            grabH = barH,
        )

        val contentAlpha = ((p - 0.16f) / 0.65f).coerceIn(0f, 1f)
        if (contentAlpha > 0.01f) {
            if (panelContentHolder.visibility != VISIBLE) {
                panelContentHolder.visibility = VISIBLE
            }
            val scale = GameSidebarMath.lerp(0.90f, 1f, p)
            val slideDist = dpF(12) * (1f - p)
            val slideX = when (liveEdge) {
                GameSidebarEdge.LEFT -> -slideDist
                GameSidebarEdge.RIGHT -> slideDist
                else -> 0f
            }
            val slideY = when (liveEdge) {
                GameSidebarEdge.TOP -> -slideDist
                GameSidebarEdge.BOTTOM -> slideDist
                else -> 0f
            }
            panelContentHolder.alpha = contentAlpha
            panelContentHolder.scaleX = scale
            panelContentHolder.scaleY = scale
            panelContentHolder.translationX = (morphW - cachedExpandedW) * 0.5f + slideX
            panelContentHolder.translationY = (morphH - cachedExpandedH) * 0.5f + slideY
        } else {
            if (panelContentHolder.visibility != INVISIBLE) {
                panelContentHolder.visibility = INVISIBLE
            }
            panelContentHolder.alpha = 0f
        }
    }

    private fun updateHandleHitZonePosition(screenW: Int, screenH: Int) {
        if (screenW <= 0 || screenH <= 0) return
        val hitW = if (committedEdge.isVerticalEdge) dp(46) else dp(88)
        val hitH = if (committedEdge.isVerticalEdge) dp(88) else dp(46)
        val (hx, hy) = GameSidebarMath.computeHandleTopLeftPx(
            edge = committedEdge,
            edgeFraction = liveFraction,
            handleWidthPx = hitW,
            handleHeightPx = hitH,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
        )
        handleHitZone.translationX = hx.toFloat()
        handleHitZone.translationY = hy.toFloat()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            handleHitZone.systemGestureExclusionRects = listOf(Rect(0, 0, hitW, hitH))
        }
    }

    private fun isTouchInsideView(target: View, event: MotionEvent): Boolean {
        val loc = IntArray(2)
        target.getLocationOnScreen(loc)
        val rx = event.rawX
        val ry = event.rawY
        return rx >= loc[0] && rx <= loc[0] + target.width &&
            ry >= loc[1] && ry <= loc[1] + target.height
    }

    private fun withAlpha(colorArgb: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt()
        return Color.argb(a, Color.red(colorArgb), Color.green(colorArgb), Color.blue(colorArgb))
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics)
            .toInt()

    private fun dpF(value: Int): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics)

    private fun dpF(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    /**
     * Fixed-bounds GPU morphing container drawing the 90%-opacity surface, grab bar, clipped
     * panel contents, and border directly in Canvas with zero per-frame `requestLayout()`.
     */
    private inner class MorphPanelContainer(context: Context) : FrameLayout(context) {
        init {
            // FrameLayout sets WILL_NOT_DRAW by default; without clearing it, View.invalidate()
            // is skipped by HWUI whenever panelContentHolder is INVISIBLE (collapsed handle),
            // causing the handle/panel to disappear over SurfaceView or TextureView layers.
            setWillNotDraw(false)
        }
        private val morphPath = Path()
        private var currentMorphW = 0f
        private var currentMorphH = 0f
        private var cornerRadii = FloatArray(8)
        private var holdDragging = false
        private var expandedBorder = false
        private var grabAlpha = 1f
        private var grabW = 0f
        private var grabH = 0f

        private var downRawX = 0f
        private var downRawY = 0f
        private var trackingSwipe = false

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val grabPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }

        fun updateMorphVisuals(
            morphW: Float,
            morphH: Float,
            radii: FloatArray,
            holdDragging: Boolean,
            expandedVisual: Boolean,
            grabAlpha: Float,
            grabW: Float,
            grabH: Float,
        ) {
            this.currentMorphW = morphW
            this.currentMorphH = morphH
            this.cornerRadii = radii
            this.holdDragging = holdDragging
            this.expandedBorder = expandedVisual
            this.grabAlpha = grabAlpha
            this.grabW = grabW
            this.grabH = grabH
            invalidate()
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (!isExpanded && morphProgress <= 0.01f) return false
            if (ev.actionMasked == MotionEvent.ACTION_DOWN &&
                (ev.x < 0f || ev.x > currentMorphW || ev.y < 0f || ev.y > currentMorphH)
            ) {
                return false
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (!isExpanded) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val scrollableBody = panelBodyScrollView.canScrollVertically(1) ||
                        panelBodyScrollView.canScrollVertically(-1)
                    trackingSwipe = !isTouchInsideView(resolutionSlider, ev) &&
                        !(scrollableBody && isTouchInsideView(panelBodyScrollView, ev))
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    if (trackingSwipe) {
                        val dx = ev.rawX - downRawX
                        val dy = ev.rawY - downRawY
                        if (GameSidebarMath.isOutwardSwipe(committedEdge, dx, dy, dpF(20))) {
                            trackingSwipe = false
                            collapse()
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    trackingSwipe = false
                }
            }
            return false
        }

        override fun dispatchDraw(canvas: Canvas) {
            val mw = currentMorphW
            val mh = currentMorphH
            if (mw <= 0f || mh <= 0f) return

            morphPath.reset()
            morphPath.addRoundRect(0f, 0f, mw, mh, cornerRadii, Path.Direction.CW)

            bgPaint.color = when {
                holdDragging -> Color.argb(GameSidebarMath.PANEL_OPACITY_ALPHA_90, 56, 56, 56) // 90% opacity
                expandedBorder -> Color.argb(GameSidebarMath.PANEL_OPACITY_ALPHA_90, 38, 38, 38) // 90% opacity
                else -> Color.argb(GameSidebarMath.PANEL_OPACITY_ALPHA_90, 31, 31, 31) // 90% opacity
            }
            canvas.drawPath(morphPath, bgPaint)

            if (panelContentHolder.visibility == VISIBLE) {
                val saveCount = canvas.save()
                canvas.clipPath(morphPath)
                super.dispatchDraw(canvas)
                canvas.restoreToCount(saveCount)
            }

            if (grabAlpha > 0.01f && grabW > 0f && grabH > 0f) {
                grabPaint.alpha = (grabAlpha * 255f).roundToInt().coerceIn(0, 255)
                val gx = (mw - grabW) * 0.5f
                val gy = (mh - grabH) * 0.5f
                val gr = min(grabW, grabH) * 0.5f
                canvas.drawRoundRect(gx, gy, gx + grabW, gy + grabH, gr, gr, grabPaint)
            }

            borderPaint.strokeWidth = when {
                holdDragging -> dpF(1.5f)
                expandedBorder -> dpF(1f)
                else -> dpF(0.8f)
            }
            borderPaint.color = when {
                holdDragging -> Color.argb(230, 255, 255, 255)
                expandedBorder -> Color.argb(72, 255, 255, 255)
                else -> Color.argb(46, 255, 255, 255)
            }
            canvas.drawPath(morphPath, borderPaint)
        }
    }

    /** Crisp 16dp vector V-chevron matching `DomreiChevronIcon` in `Domrei-UI-Components`. */
    private inner class DropdownChevronView(context: Context) : View(context) {
        private val chevronPath = Path()
        private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = dpF(1.8f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            chevronPath.reset()
            chevronPath.moveTo(w * 0.22f, h * 0.36f)
            chevronPath.lineTo(w * 0.50f, h * 0.64f)
            chevronPath.lineTo(w * 0.78f, h * 0.36f)
            canvas.drawPath(chevronPath, chevronPaint)
        }
    }

    /**
     * Custom Android View slider mirroring `DomreiSlider` in `Domrei-UI-Components`:
     * thin `5dp` rounded track, horizontal `accent -> accentSecondary` fill gradient,
     * crisp `16dp` rounded-square thumb (`4dp` corner radius) with subtle white border,
     * and immediate touch-down + continuous drag tracking across the full track.
     */
    private inner class DomreiPercentSlider(
        context: Context,
        private val minValue: Int,
        private val maxValue: Int,
        initialValue: Int,
        private val accentColor: Int,
        private val secondaryAccentColor: Int,
        private val onValueChanged: (Int) -> Unit,
        private val onValueCommitted: (Int) -> Unit,
    ) : View(context) {

        private var value: Int = initialValue.coerceIn(minValue, maxValue)
        private var isPressedTrack: Boolean = false

        fun setValue(next: Int) {
            val clamped = next.coerceIn(minValue, maxValue)
            if (value != clamped) {
                value = clamped
                invalidate()
            }
        }
        private var lastFillWidth: Float = -1f

        private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(38, 255, 255, 255)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = accentColor
        }
        private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(217, 255, 255, 255)
            strokeWidth = dpF(1.1f)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val baseThumbSize = dpF(16)
            val thumbSize = if (isPressedTrack) dpF(18) else baseThumbSize
            val padX = dpF(9)
            val trackLeft = padX
            val trackRight = (w - padX).coerceAtLeast(trackLeft + 1f)
            val trackWidth = (trackRight - trackLeft).coerceAtLeast(1f)
            val trackHeight = dpF(5)
            val trackCorner = dpF(4)
            val centerY = h * 0.5f
            val trackTop = centerY - trackHeight * 0.5f
            val trackBottom = centerY + trackHeight * 0.5f

            canvas.drawRoundRect(
                trackLeft,
                trackTop,
                trackRight,
                trackBottom,
                trackCorner,
                trackCorner,
                trackBgPaint,
            )

            val span = (maxValue - minValue).toFloat().coerceAtLeast(1f)
            val fraction = ((value - minValue).toFloat() / span).coerceIn(0f, 1f)
            val thumbCenterX = trackLeft + trackWidth * fraction
            if (lastFillWidth != trackWidth) {
                lastFillWidth = trackWidth
                fillPaint.shader = LinearGradient(
                    trackLeft,
                    0f,
                    trackRight,
                    0f,
                    accentColor,
                    secondaryAccentColor,
                    Shader.TileMode.CLAMP,
                )
            }
            if (thumbCenterX > trackLeft + 0.5f) {
                canvas.drawRoundRect(
                    trackLeft,
                    trackTop,
                    thumbCenterX,
                    trackBottom,
                    trackCorner,
                    trackCorner,
                    fillPaint,
                )
            }

            val halfThumb = thumbSize * 0.5f
            val thumbLeft = thumbCenterX - halfThumb
            val thumbTop = centerY - halfThumb
            val thumbRight = thumbCenterX + halfThumb
            val thumbBottom = centerY + halfThumb
            val thumbCorner = dpF(4)
            canvas.drawRoundRect(thumbLeft, thumbTop, thumbRight, thumbBottom, thumbCorner, thumbCorner, thumbFillPaint)
            canvas.drawRoundRect(thumbLeft, thumbTop, thumbRight, thumbBottom, thumbCorner, thumbCorner, thumbStrokePaint)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isPressedTrack = true
                    updateValueFromTouchX(event.x)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    updateValueFromTouchX(event.x)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    updateValueFromTouchX(event.x)
                    isPressedTrack = false
                    invalidate()
                    performClick()
                    onValueCommitted(value)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isPressedTrack = false
                    invalidate()
                    onValueCommitted(value)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateValueFromTouchX(touchX: Float) {
            val padX = dpF(9)
            val trackLeft = padX
            val trackRight = (width.toFloat() - padX).coerceAtLeast(trackLeft + 1f)
            val fraction = ((touchX - trackLeft) / (trackRight - trackLeft)).coerceIn(0f, 1f)
            val span = (maxValue - minValue).toFloat().coerceAtLeast(1f)
            val next = (minValue + fraction * span).roundToInt().coerceIn(minValue, maxValue)
            if (next != value) {
                value = next
                invalidate()
                onValueChanged(value)
            }
        }
    }
}
