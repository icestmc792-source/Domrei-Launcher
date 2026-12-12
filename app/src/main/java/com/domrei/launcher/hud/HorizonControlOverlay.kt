package com.domrei.launcher.hud

import com.domrei.gameengine.controls.GameControlBindingType
import com.domrei.gameengine.controls.GameControlButton
import com.domrei.gameengine.controls.GameControlDPad
import com.domrei.gameengine.controls.GameControlJoystick
import com.domrei.gameengine.controls.GameControlLayoutDocument
import com.domrei.gameengine.controls.GameControlsCodec

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lightweight, multi-touch HUD container rendering the active [GameControlLayoutDocument]
 * over `GameActivity`'s game surface. Each control element is its own split-touch child View so
 * camera look drags and multi-button/joystick presses work simultaneously in any finger order,
 * while empty space lets every touch pass straight through to the game surface.
 */
@SuppressLint("ViewConstructor")
class HorizonControlOverlay(
    context: Context,
    private val accentColor: Int,
    private val onGlfwKeyEvent: (glfwKeyCode: Int, pressed: Boolean) -> Unit,
    private val onGlfwMouseButton: (buttonIndex: Int, pressed: Boolean) -> Unit,
    private val onCameraLookDelta: (dx: Float, dy: Float) -> Unit = { _, _ -> },
) : FrameLayout(context) {

    /** Receives one line per laid-out control and per key/mouse edge; the launcher logs them. */
    var debugSink: ((String) -> Unit)? = null

    /** An empty-space touch (camera look, tap, cursor); the launcher supplies the behaviour. */
    var onEmptyTouch: ((MotionEvent) -> Boolean)? = null

    /**
     * The bottom full-screen child. Keeping it in the same ViewGroup as the control leaves is what
     * makes Android's split dispatch route one finger to it and another to a button, in either
     * press order.
     *
     * A split stream starts at the finger that came down later, so the coordinates are made
     * relative to this full-screen surface (its top left is the screen's) for the HUD root, which
     * sees one event for every finger across every stream.
     */
    private inner class LookSurface(context: Context) : View(context) {
        override fun onTouchEvent(event: MotionEvent): Boolean =
            onEmptyTouch?.invoke(event) == true
    }

    private val lookSurface = LookSurface(context)

    private var document: GameControlLayoutDocument = GameControlLayoutDocument()
    private var hasAppliedDocument: Boolean = false
    private var controlsHidden: Boolean = false

    private val keyPressCounts = HashMap<Int, Int>()
    private val mousePressCounts = HashMap<Int, Int>()
    private val controlViews = mutableListOf<BaseControlElementView>()

    init {
        isMotionEventSplittingEnabled = true
        isClickable = false
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        addView(lookSurface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setControlsHidden(hidden: Boolean) {
        if (controlsHidden == hidden) return
        controlsHidden = hidden
        if (hidden) releaseAllActiveInputs()
        // The look surface stays: hiding the buttons must not disable camera look.
        controlViews.forEach { it.visibility = if (hidden) GONE else VISIBLE }
    }

    fun isControlsHidden(): Boolean = controlsHidden

    fun setLayoutDocument(nextDocument: GameControlLayoutDocument) {
        if (hasAppliedDocument && document == nextDocument) return
        releaseAllActiveInputs()
        document = nextDocument
        hasAppliedDocument = true
        rebuildChildViews()
    }

    fun releaseAllActiveInputs() {
        controlViews.forEach { it.resetActiveState() }
        if (keyPressCounts.isNotEmpty()) {
            val activeKeys = keyPressCounts.keys.toList()
            keyPressCounts.clear()
            activeKeys.forEach { key ->
                if (key != 0) onGlfwKeyEvent(key, false)
            }
        }
        if (mousePressCounts.isNotEmpty()) {
            val activeButtons = mousePressCounts.keys.toList()
            mousePressCounts.clear()
            activeButtons.forEach { btn ->
                onGlfwMouseButton(btn, false)
            }
        }
    }

    override fun onDetachedFromWindow() {
        releaseAllActiveInputs()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        lookSurface.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
        )
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is BaseControlElementView && child.visibility != GONE) {
                val elemW = child.elementWidthPx.coerceAtLeast(1)
                val elemH = child.elementHeightPx.coerceAtLeast(1)
                child.measure(
                    MeasureSpec.makeMeasureSpec(elemW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(elemH, MeasureSpec.EXACTLY),
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val canvasW = (right - left).toFloat()
        val canvasH = (bottom - top).toFloat()
        if (canvasW <= 0f || canvasH <= 0f) return
        lookSurface.layout(0, 0, right - left, bottom - top)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is BaseControlElementView) {
                val elemW = child.elementWidthPx.coerceAtLeast(1)
                val elemH = child.elementHeightPx.coerceAtLeast(1)
                val (posX, posY) = GameControlsCodec.computeTopLeftPx(
                    xFraction = child.xFraction,
                    yFraction = child.yFraction,
                    elementWidthPx = elemW.toFloat(),
                    elementHeightPx = elemH.toFloat(),
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                )
                val l = posX.roundToInt()
                val t = posY.roundToInt()
                child.layout(l, t, l + elemW, t + elemH)
                debugSink?.invoke("hud rect ${child.debugName} $l,$t ${elemW}x${elemH}")
            }
        }
    }

    private fun rebuildChildViews() {
        controlViews.forEach { removeView(it) }
        controlViews.clear()

        document.buttons.forEach { btn ->
            val v = ButtonControlView(context, btn)
            controlViews += v
            addView(v, LayoutParams(v.elementWidthPx, v.elementHeightPx))
        }
        document.dpads.forEach { pad ->
            val v = DPadControlView(context, pad)
            controlViews += v
            addView(v, LayoutParams(v.elementWidthPx, v.elementHeightPx))
        }
        document.joysticks.forEach { joy ->
            val v = JoystickControlView(context, joy)
            controlViews += v
            addView(v, LayoutParams(v.elementWidthPx, v.elementHeightPx))
        }
        requestLayout()
    }

    private fun acquireBinding(type: GameControlBindingType, keyCode: Int) {
        when (type) {
            GameControlBindingType.KEY -> acquireKey(keyCode)
            GameControlBindingType.MOUSE_LEFT -> acquireMouseButton(0)
            GameControlBindingType.MOUSE_RIGHT -> acquireMouseButton(1)
            GameControlBindingType.MOUSE_MIDDLE -> acquireMouseButton(2)
        }
    }

    private fun releaseBinding(type: GameControlBindingType, keyCode: Int) {
        when (type) {
            GameControlBindingType.KEY -> releaseKey(keyCode)
            GameControlBindingType.MOUSE_LEFT -> releaseMouseButton(0)
            GameControlBindingType.MOUSE_RIGHT -> releaseMouseButton(1)
            GameControlBindingType.MOUSE_MIDDLE -> releaseMouseButton(2)
        }
    }

    private fun acquireKey(keyCode: Int) {
        if (keyCode == 0) return
        val prev = keyPressCounts[keyCode] ?: 0
        keyPressCounts[keyCode] = prev + 1
        if (prev == 0) {
            debugSink?.invoke("hud key $keyCode down")
            onGlfwKeyEvent(keyCode, true)
        }
    }

    private fun releaseKey(keyCode: Int) {
        if (keyCode == 0) return
        val prev = keyPressCounts[keyCode] ?: return
        if (prev <= 1) {
            keyPressCounts.remove(keyCode)
            debugSink?.invoke("hud key $keyCode up")
            onGlfwKeyEvent(keyCode, false)
        } else {
            keyPressCounts[keyCode] = prev - 1
        }
    }

    private fun acquireMouseButton(buttonIndex: Int) {
        val prev = mousePressCounts[buttonIndex] ?: 0
        mousePressCounts[buttonIndex] = prev + 1
        if (prev == 0) {
            debugSink?.invoke("hud mouse $buttonIndex down")
            onGlfwMouseButton(buttonIndex, true)
        }
    }

    private fun releaseMouseButton(buttonIndex: Int) {
        val prev = mousePressCounts[buttonIndex] ?: return
        if (prev <= 1) {
            mousePressCounts.remove(buttonIndex)
            debugSink?.invoke("hud mouse $buttonIndex up")
            onGlfwMouseButton(buttonIndex, false)
        } else {
            mousePressCounts[buttonIndex] = prev - 1
        }
    }

    private fun dpF(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun dp(value: Float): Int = dpF(value).roundToInt().coerceAtLeast(1)

    private fun colorWithAlpha(rgbColor: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(rgbColor), Color.green(rgbColor), Color.blue(rgbColor))
    }

    private abstract inner class BaseControlElementView(context: Context) : View(context) {
        abstract val debugName: String
        abstract val xFraction: Float
        abstract val yFraction: Float
        abstract val elementWidthPx: Int
        abstract val elementHeightPx: Int
        abstract fun resetActiveState()
    }

    private inner class ButtonControlView(
        context: Context,
        private val spec: GameControlButton,
    ) : BaseControlElementView(context) {
        override val debugName: String = spec.id
        override val xFraction: Float = spec.xFraction
        override val yFraction: Float = spec.yFraction
        override val elementWidthPx: Int = dp(spec.widthDp)
        override val elementHeightPx: Int = dp(spec.heightDp)

        private val cornerPx: Float = dpF(
            GameControlsCodec.cornerRadiusDpForPercent(spec.widthDp, spec.heightDp, spec.cornerRadiusPercent),
        )
        private val hintText: String? = run {
            val bindingText = GameControlsCodec.labelForBinding(spec.bindingType, spec.glfwKeyCode)
            if (spec.heightDp >= 48f && (!bindingText.equals(spec.label, ignoreCase = true) || spec.isToggle)) {
                if (spec.isToggle) "$bindingText · T" else bindingText
            } else {
                null
            }
        }
        private var isTouchDown = false
        private var isToggledOn = false
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var downLocalX = 0f
        private var downLocalY = 0f
        private var lastLocalX = 0f
        private var lastLocalY = 0f
        private var swipeRotateActive = false
        private val touchSlopSq = ViewConfiguration.get(context).scaledTouchSlop.let { it * it }.toFloat()
        private val rect = RectF()

        private val normalFillColor = colorWithAlpha(Color.rgb(26, 34, 46), spec.opacity)
        private val activeFillColor = colorWithAlpha(
            Color.rgb(42, 56, 76),
            (spec.opacity + 0.16f).coerceIn(0.18f, 1f),
        )
        private val normalStrokeColor = colorWithAlpha(Color.WHITE, 0.45f)
        private val activeStrokeColor = colorWithAlpha(accentColor, 0.92f)
        private val normalStrokeW = dpF(1f)
        private val activeStrokeW = dpF(1.8f)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 220, 230, 242)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f, resources.displayMetrics)
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
        }
        private var ellipsizedLabel: String = spec.label
        private var lastMeasuredW = 0f
        private var labelBaselineY = 0f
        private var hintBaselineY = 0f

        override fun resetActiveState() {
            isTouchDown = false
            isToggledOn = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val halfStroke = dpF(1.2f)
            rect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
            val availTextW = (w - dpF(8f)).coerceAtLeast(8f)
            if (availTextW != lastMeasuredW) {
                lastMeasuredW = availTextW
                ellipsizedLabel = TextUtils.ellipsize(spec.label, labelPaint, availTextW, TextUtils.TruncateAt.END).toString()
            }
            val labelMetrics = labelPaint.fontMetrics
            if (hintText != null) {
                val hintMetrics = hintPaint.fontMetrics
                val gap = dpF(1f)
                val labelH = labelMetrics.descent - labelMetrics.ascent
                val totalH = labelH + (hintMetrics.descent - hintMetrics.ascent) + gap
                val topY = (h - totalH) * 0.5f
                labelBaselineY = topY - labelMetrics.ascent
                hintBaselineY = topY + labelH + gap - hintMetrics.ascent
            } else {
                labelBaselineY = h * 0.5f - (labelMetrics.ascent + labelMetrics.descent) * 0.5f
            }
        }

        override fun onDraw(canvas: Canvas) {
            val active = isTouchDown || isToggledOn
            fillPaint.color = if (active) activeFillColor else normalFillColor
            canvas.drawRoundRect(rect, cornerPx, cornerPx, fillPaint)

            strokePaint.strokeWidth = if (active) activeStrokeW else normalStrokeW
            strokePaint.color = if (active) activeStrokeColor else normalStrokeColor
            canvas.drawRoundRect(rect, cornerPx, cornerPx, strokePaint)

            val cx = width * 0.5f
            canvas.drawText(ellipsizedLabel, cx, labelBaselineY, labelPaint)
            if (hintText != null) {
                canvas.drawText(hintText, cx, hintBaselineY, hintPaint)
            }
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    downLocalX = event.getX(0)
                    downLocalY = event.getY(0)
                    lastLocalX = downLocalX
                    lastLocalY = downLocalY
                    swipeRotateActive = false
                    if (!isTouchDown) {
                        isTouchDown = true
                        if (!spec.isToggle) {
                            acquireBinding(spec.bindingType, spec.glfwKeyCode)
                        }
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // A split event can deliver this button's first pointer as POINTER_DOWN
                    // when another finger already owns the look surface: adopt and press it.
                    if (!isTouchDown) {
                        val index = event.actionIndex
                        activePointerId = event.getPointerId(index)
                        downLocalX = event.getX(index)
                        downLocalY = event.getY(index)
                        lastLocalX = downLocalX
                        lastLocalY = downLocalY
                        swipeRotateActive = false
                        isTouchDown = true
                        if (!spec.isToggle) {
                            acquireBinding(spec.bindingType, spec.glfwKeyCode)
                        }
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isTouchDown) {
                        val idx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                            event.findPointerIndex(activePointerId)
                        } else {
                            0
                        }
                        if (idx >= 0) {
                            val curX = event.getX(idx)
                            val curY = event.getY(idx)
                            if (!swipeRotateActive) {
                                val distX = curX - downLocalX
                                val distY = curY - downLocalY
                                if (distX * distX + distY * distY >= touchSlopSq) {
                                    swipeRotateActive = true
                                    lastLocalX = curX
                                    lastLocalY = curY
                                }
                            } else {
                                val dx = curX - lastLocalX
                                val dy = curY - lastLocalY
                                lastLocalX = curX
                                lastLocalY = curY
                                if (dx != 0f || dy != 0f) {
                                    onCameraLookDelta(dx, dy)
                                }
                            }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val pointerId = event.getPointerId(event.actionIndex)
                    if (pointerId == activePointerId) {
                        finishButtonPress(performClickAction = true)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (isTouchDown) {
                        finishButtonPress(performClickAction = true)
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (isTouchDown) {
                        finishButtonPress(performClickAction = false)
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun finishButtonPress(performClickAction: Boolean) {
            activePointerId = MotionEvent.INVALID_POINTER_ID
            swipeRotateActive = false
            isTouchDown = false
            if (performClickAction) {
                if (spec.isToggle) {
                    isToggledOn = !isToggledOn
                    if (isToggledOn) {
                        acquireBinding(spec.bindingType, spec.glfwKeyCode)
                    } else {
                        releaseBinding(spec.bindingType, spec.glfwKeyCode)
                    }
                } else {
                    releaseBinding(spec.bindingType, spec.glfwKeyCode)
                }
                performClick()
            } else if (!spec.isToggle) {
                releaseBinding(spec.bindingType, spec.glfwKeyCode)
            }
            invalidate()
        }
    }

    private data class DPadCellRegion(
        val col: Int,
        val row: Int,
        val keyCode: Int,
        val isCenter: Boolean,
        val label: String,
        val rect: RectF = RectF(),
        var textBaselineY: Float = 0f,
    )

    private inner class DPadControlView(
        context: Context,
        private val spec: GameControlDPad,
    ) : BaseControlElementView(context) {
        override val debugName: String = spec.id
        override val xFraction: Float = spec.xFraction
        override val yFraction: Float = spec.yFraction
        override val elementWidthPx: Int = dp(spec.sizeDp)
        override val elementHeightPx: Int = dp(spec.sizeDp)

        private val gapDp = (spec.sizeDp * 0.03f).coerceIn(2f, 5f)
        private val cellSizeDp = ((spec.sizeDp - gapDp * 2f) / 3f).coerceAtLeast(14f)
        private val cellCornerPx = dpF(
            GameControlsCodec.cornerRadiusDpForPercent(cellSizeDp, cellSizeDp, spec.cornerRadiusPercent),
        )
        private val cells = buildList {
            add(
                DPadCellRegion(
                    col = 1,
                    row = 0,
                    keyCode = spec.upKeyCode,
                    isCenter = false,
                    label = GameControlsCodec.shortLabelForKeyCode(spec.upKeyCode),
                ),
            )
            add(
                DPadCellRegion(
                    col = 0,
                    row = 1,
                    keyCode = spec.leftKeyCode,
                    isCenter = false,
                    label = GameControlsCodec.shortLabelForKeyCode(spec.leftKeyCode),
                ),
            )
            if (spec.centerKeyCode != 0) {
                add(
                    DPadCellRegion(
                        col = 1,
                        row = 1,
                        keyCode = spec.centerKeyCode,
                        isCenter = true,
                        label = GameControlsCodec.shortLabelForKeyCode(spec.centerKeyCode),
                    ),
                )
            }
            add(
                DPadCellRegion(
                    col = 2,
                    row = 1,
                    keyCode = spec.rightKeyCode,
                    isCenter = false,
                    label = GameControlsCodec.shortLabelForKeyCode(spec.rightKeyCode),
                ),
            )
            add(
                DPadCellRegion(
                    col = 1,
                    row = 2,
                    keyCode = spec.downKeyCode,
                    isCenter = false,
                    label = GameControlsCodec.shortLabelForKeyCode(spec.downKeyCode),
                ),
            )
        }
        private val cellLefts = FloatArray(cells.size)
        private val cellTops = FloatArray(cells.size)
        private val cellRights = FloatArray(cells.size)
        private val cellBottoms = FloatArray(cells.size)
        private var activeCell: DPadCellRegion? = null
        private var activePointerId = MotionEvent.INVALID_POINTER_ID

        private val normalFillColor = colorWithAlpha(Color.rgb(26, 34, 46), spec.opacity)
        private val centerFillColor = colorWithAlpha(Color.rgb(40, 52, 70), spec.opacity)
        private val pressedFillColor = colorWithAlpha(
            Color.rgb(46, 62, 84),
            (spec.opacity + 0.16f).coerceIn(0.18f, 1f),
        )
        private val normalStrokeColor = colorWithAlpha(Color.WHITE, 0.45f)
        private val pressedStrokeColor = colorWithAlpha(accentColor, 0.92f)
        private val normalStrokeW = dpF(1f)
        private val pressedStrokeW = dpF(1.6f)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val normalSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        private val centerSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f, resources.displayMetrics)

        override fun resetActiveState() {
            activePointerId = MotionEvent.INVALID_POINTER_ID
            activeCell = null
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val gapPx = dpF(gapDp)
            val cellPx = dpF(cellSizeDp)
            cells.forEachIndexed { index, cell ->
                val l = cell.col * (cellPx + gapPx)
                val t = cell.row * (cellPx + gapPx)
                val r = l + cellPx
                val b = t + cellPx
                cell.rect.set(l, t, r, b)
                cellLefts[index] = l
                cellTops[index] = t
                cellRights[index] = r
                cellBottoms[index] = b
                textPaint.textSize = if (cell.isCenter) centerSizePx else normalSizePx
                val fm = textPaint.fontMetrics
                cell.textBaselineY = cell.rect.centerY() - (fm.ascent + fm.descent) * 0.5f
            }
        }

        override fun onDraw(canvas: Canvas) {
            for (i in cells.indices) {
                val cell = cells[i]
                val pressed = cell === activeCell
                fillPaint.color = when {
                    pressed -> pressedFillColor
                    cell.isCenter -> centerFillColor
                    else -> normalFillColor
                }
                canvas.drawRoundRect(cell.rect, cellCornerPx, cellCornerPx, fillPaint)

                strokePaint.strokeWidth = if (pressed) pressedStrokeW else normalStrokeW
                strokePaint.color = if (pressed) pressedStrokeColor else normalStrokeColor
                canvas.drawRoundRect(cell.rect, cellCornerPx, cellCornerPx, strokePaint)

                textPaint.textSize = if (cell.isCenter) centerSizePx else normalSizePx
                canvas.drawText(cell.label, cell.rect.centerX(), cell.textBaselineY, textPaint)
            }
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val hit = findCellAt(event.x, event.y) ?: return false
                    activePointerId = event.getPointerId(0)
                    updateActiveCell(hit)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (activeCell == null) {
                        val index = event.actionIndex
                        val hit = findCellAt(event.getX(index), event.getY(index))
                        if (hit != null) {
                            activePointerId = event.getPointerId(index)
                            updateActiveCell(hit)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        event.findPointerIndex(activePointerId)
                    } else {
                        0
                    }
                    if (idx < 0) return true
                    val x = event.getX(idx)
                    val y = event.getY(idx)
                    // Resolve exact cell first; fall back to nearest cell when dragging across
                    // inter-cell gaps or outside borders so held directional movement never stalls.
                    val hit = findCellAt(x, y) ?: nearestCellAt(x, y)
                    if (hit !== activeCell) {
                        updateActiveCell(hit)
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val pointerId = event.getPointerId(event.actionIndex)
                    if (pointerId == activePointerId) {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        updateActiveCell(null)
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    updateActiveCell(null)
                    performClick()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    updateActiveCell(null)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun findCellAt(x: Float, y: Float): DPadCellRegion? {
            for (i in cells.indices) {
                val c = cells[i]
                if (c.rect.contains(x, y)) return c
            }
            return null
        }

        private fun nearestCellAt(x: Float, y: Float): DPadCellRegion? {
            val idx = GameControlsCodec.findNearestBoxIndex(
                x = x,
                y = y,
                lefts = cellLefts,
                tops = cellTops,
                rights = cellRights,
                bottoms = cellBottoms,
            )
            return if (idx in cells.indices) cells[idx] else null
        }

        private fun updateActiveCell(next: DPadCellRegion?) {
            val prev = activeCell
            if (prev === next) return
            if (prev != null) {
                releaseKey(prev.keyCode)
            }
            activeCell = next
            if (next != null) {
                acquireKey(next.keyCode)
            }
            invalidate()
        }
    }

    private inner class JoystickControlView(
        context: Context,
        private val spec: GameControlJoystick,
    ) : BaseControlElementView(context) {
        override val debugName: String = spec.id
        override val xFraction: Float = spec.xFraction
        override val yFraction: Float = spec.yFraction
        override val elementWidthPx: Int = dp(spec.sizeDp)
        override val elementHeightPx: Int = dp(spec.sizeDp)

        private val outerCornerPx = dpF(
            GameControlsCodec.cornerRadiusDpForPercent(spec.sizeDp, spec.sizeDp, spec.cornerRadiusPercent),
        )
        private val deadzoneRadiusPx = dpF((spec.sizeDp * spec.deadzoneFraction.coerceIn(0.05f, 0.45f) * 1.8f).coerceAtLeast(16f)) * 0.5f
        private val knobRadiusPx = dpF((spec.sizeDp * 0.36f).coerceAtLeast(18f)) * 0.5f
        private val boundsRect = RectF()

        private var isDraggingKnob = false
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var knobOffsetX = 0f
        private var knobOffsetY = 0f
        private var heldW = false
        private var heldS = false
        private var heldA = false
        private var heldD = false

        private val baseFillColor = colorWithAlpha(Color.rgb(26, 34, 46), spec.opacity)
        private val knobFillColor = colorWithAlpha(
            Color.rgb(51, 66, 87),
            (spec.opacity + 0.14f).coerceIn(0.18f, 1f),
        )
        private val normalBaseStrokeColor = colorWithAlpha(Color.WHITE, 0.45f)
        private val activeBaseStrokeColor = colorWithAlpha(accentColor, 0.9f)
        private val normalKnobStrokeColor = colorWithAlpha(Color.WHITE, 0.65f)
        private val normalBaseStrokeW = dpF(1.2f)
        private val activeBaseStrokeW = dpF(1.8f)

        private val baseFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = baseFillColor
        }
        private val baseStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val deadzonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1f)
            color = colorWithAlpha(Color.WHITE, (spec.opacity * 0.35f).coerceIn(0.08f, 0.35f))
        }
        private val knobFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = knobFillColor
        }
        private val knobStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.2f)
        }

        override fun resetActiveState() {
            isDraggingKnob = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            knobOffsetX = 0f
            knobOffsetY = 0f
            updateDirectionalKeys(w = false, s = false, a = false, d = false)
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val inset = dpF(1.2f)
            boundsRect.set(inset, inset, w - inset, h - inset)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRoundRect(boundsRect, outerCornerPx, outerCornerPx, baseFillPaint)

            baseStrokePaint.strokeWidth = if (isDraggingKnob) activeBaseStrokeW else normalBaseStrokeW
            baseStrokePaint.color = if (isDraggingKnob) activeBaseStrokeColor else normalBaseStrokeColor
            canvas.drawRoundRect(boundsRect, outerCornerPx, outerCornerPx, baseStrokePaint)

            val cx = width * 0.5f
            val cy = height * 0.5f
            canvas.drawCircle(cx, cy, deadzoneRadiusPx, deadzonePaint)

            knobStrokePaint.color = if (isDraggingKnob) accentColor else normalKnobStrokeColor
            canvas.drawCircle(cx + knobOffsetX, cy + knobOffsetY, knobRadiusPx, knobFillPaint)
            canvas.drawCircle(cx + knobOffsetX, cy + knobOffsetY, knobRadiusPx, knobStrokePaint)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    isDraggingKnob = true
                    updateThumbPosition(event.x, event.y)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (!isDraggingKnob) {
                        val index = event.actionIndex
                        activePointerId = event.getPointerId(index)
                        isDraggingKnob = true
                        updateThumbPosition(event.getX(index), event.getY(index))
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isDraggingKnob) {
                        val idx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                            event.findPointerIndex(activePointerId)
                        } else {
                            0
                        }
                        if (idx >= 0) {
                            updateThumbPosition(event.getX(idx), event.getY(idx))
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val pointerId = event.getPointerId(event.actionIndex)
                    if (isDraggingKnob && pointerId == activePointerId) {
                        resetActiveState()
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingKnob) {
                        resetActiveState()
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            performClick()
                        }
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateThumbPosition(touchX: Float, touchY: Float) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val maxTravel = (min(cx, cy) - knobRadiusPx - dpF(3f)).coerceAtLeast(1f)
            val dx = touchX - cx
            val dy = touchY - cy
            val dist = hypot(dx, dy)
            val scale = if (dist > maxTravel) maxTravel / dist else 1f
            knobOffsetX = dx * scale
            knobOffsetY = dy * scale

            val normX = knobOffsetX / maxTravel
            val normY = knobOffsetY / maxTravel
            val threshold = spec.deadzoneFraction.coerceIn(0.05f, 0.45f).coerceAtLeast(0.24f)
            updateDirectionalKeys(
                w = normY <= -threshold,
                s = normY >= threshold,
                a = normX <= -threshold,
                d = normX >= threshold,
            )
            invalidate()
        }

        private fun updateDirectionalKeys(w: Boolean, s: Boolean, a: Boolean, d: Boolean) {
            if (w != heldW) {
                heldW = w
                if (w) acquireKey(KEY_W) else releaseKey(KEY_W)
            }
            if (s != heldS) {
                heldS = s
                if (s) acquireKey(KEY_S) else releaseKey(KEY_S)
            }
            if (a != heldA) {
                heldA = a
                if (a) acquireKey(KEY_A) else releaseKey(KEY_A)
            }
            if (d != heldD) {
                heldD = d
                if (d) acquireKey(KEY_D) else releaseKey(KEY_D)
            }
        }
    }

    companion object {
        private const val KEY_W = 87
        private const val KEY_A = 65
        private const val KEY_S = 83
        private const val KEY_D = 68
    }
}
