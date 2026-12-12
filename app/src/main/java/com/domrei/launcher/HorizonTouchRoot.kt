package com.domrei.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Horizon HUD root. The control overlay and the sidebar are its children; the overlay owns
 * the empty-space look layer (inside its own ViewGroup, so Android's split dispatch can route one
 * finger to the look layer and another to a button in either press order).
 *
 * This class supplies the look/click/cursor behaviour that the Java engine gets from its game
 * surface, and draws the optional virtual pointer.
 */
internal class HorizonTouchRoot(context: Context) : FrameLayout(context) {
    /** An empty-screen touch moved. Absolute position in the view's pixels, and whether it is down. */
    var onPointer: ((x: Float, y: Float, down: Boolean) -> Unit)? = null

    /** An empty-screen tap ended without a drag: a click at this position. */
    var onTap: ((x: Float, y: Float) -> Unit)? = null

    /** An empty-screen drag moved by this much since the previous one: camera look. */
    var onLook: ((dx: Float, dy: Float) -> Unit)? = null

    /** A menu drag scrolled by this many lines (horizontal, vertical); positive is content-moving. */
    var onScroll: ((dx: Float, dy: Float) -> Unit)? = null

    /** When on, drags move the drawn pointer and a tap clicks at it instead of turning the view. */
    var mouseMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                if (width > 0 && height > 0) {
                    cursorX = width / 2f
                    cursorY = height / 2f
                    cursorPlaced = true
                }
            }
            invalidate()
        }

    /** How far the drawn pointer moves per touch pixel (1 = follows the finger). */
    var pointerSpeed: Float = 1f

    /** Whether the drawn pointer may be shown at all (menus yes, gameplay no). */
    var cursorAllowed: () -> Boolean = { true }

    /**
     * Over the world, the client owns tap/hold gestures (place/attack on tap, break/use on hold).
     * The HUD then forwards only the down/up edges, not a synthetic click on a tap.
     */
    var gestureMode: Boolean = false

    private var activeId = MotionEvent.INVALID_POINTER_ID
    private var cursorPointer = MotionEvent.INVALID_POINTER_ID
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var dragged = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** Drag distance kept until it adds up to a wheel step ([emitScroll]). */
    private var scrollAccX = 0f
    private var scrollAccY = 0f

    private var cursorX = 0f
    private var cursorY = 0f
    private var cursorPlaced = false

    private val cursorDrawable: Drawable? by lazy {
        resources.getDrawable(R.drawable.mouse_cursor, null)
    }
    private val cursorDest = Rect()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!cursorPlaced && w > 0 && h > 0) {
            cursorX = w / 2f
            cursorY = h / 2f
            cursorPlaced = true
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!mouseMode || !cursorAllowed()) return
        val drawable = cursorDrawable ?: return
        // The arrow is a vector with its own dark outline, so it is drawn once, at whole pixels:
        // crisp on every density, and the tip is the touch point.
        val height = dp(24f).roundToInt().coerceAtLeast(1)
        val width = (height.toFloat() * drawable.intrinsicWidth /
            drawable.intrinsicHeight.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
        val left = cursorX.roundToInt()
        val top = cursorY.roundToInt()
        cursorDest.set(left, top, left + width, top + height)
        drawable.bounds = cursorDest
        drawable.draw(canvas)
    }

    /**
     * An empty-space touch forwarded by the control overlay's look layer. It can arrive as a
     * split `ACTION_POINTER_DOWN` when another finger already holds a button, so it adopts the
     * pointer instead of assuming it is pointer 0.
     */
    fun handleEmptyTouch(event: MotionEvent): Boolean {
        // The drawn pointer belongs to screens. Over the world the same drag turns the camera,
        // even with the mouse option on: the client hides the pointer there (`cursorAllowed`).
        if (mouseMode && cursorAllowed()) return cursorTouch(event)
        val menu = cursorAllowed()
        val gesture = gestureMode && !menu
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                if (activeId == MotionEvent.INVALID_POINTER_ID) {
                    activeId = id
                    lastX = event.getX(index)
                    lastY = event.getY(index)
                    downX = lastX
                    downY = lastY
                    dragged = false
                    scrollAccX = 0f
                    scrollAccY = 0f
                    HorizonLog.note("touch down at ${lastX.toInt()},${lastY.toInt()}")
                    onPointer?.invoke(lastX, lastY, true)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index =
                    if (activeId != MotionEvent.INVALID_POINTER_ID) event.findPointerIndex(activeId) else -1
                if (index < 0) return true
                val x = event.getX(index)
                val y = event.getY(index)
                // The camera must start on the first pixel of movement: waiting for the touch
                // slop leaves a dead zone at the start of every drag. The slop is still used for
                // the tap/click decision, from the down point, so a tap stays a tap.
                if (!dragged && (abs(x - downX) > slop || abs(y - downY) > slop)) {
                    dragged = true
                }
                val dx = x - lastX
                val dy = y - lastY
                if (dx != 0f || dy != 0f) {
                    if (menu) {
                        // A menu: the finger drags a list. The pointer still follows it so a tap
                        // lands where it is; the movement is a wheel scroll, not a camera turn.
                        emitScroll(dx, dy)
                    } else if (!gesture || dragged) {
                        // In gesture mode a turn only starts past the tap slop, so a still finger
                        // can become a hold instead of being read as a camera drag.
                        onLook?.invoke(dx, dy)
                    }
                    // In gesture mode the client tracks the down/up edges itself; sending a
                    // pointer on every move would restart its tap timer.
                    if (!gesture) onPointer?.invoke(x, y, true)
                }
                lastX = x
                lastY = y
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                if (event.getPointerId(index) == activeId) {
                    finishLook(event.getX(index), event.getY(index))
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (activeId != MotionEvent.INVALID_POINTER_ID) {
                    onPointer?.invoke(lastX, lastY, false)
                    activeId = MotionEvent.INVALID_POINTER_ID
                }
                scrollAccX = 0f
                scrollAccY = 0f
                return true
            }
        }
        return false
    }

    /** Turns drag pixels into whole wheel lines once they add up, so a menu scrolls smoothly. */
    private fun emitScroll(dxPx: Float, dyPx: Float) {
        val scroll = onScroll ?: return
        scrollAccX += dxPx
        scrollAccY += dyPx
        val step = dp(44f).coerceAtLeast(1f)
        if (abs(scrollAccX) < step && abs(scrollAccY) < step) return
        // The content follows the finger: dragging down reveals what is above (scroll up, +y).
        scroll(-scrollAccX / step, scrollAccY / step)
        scrollAccX = 0f
        scrollAccY = 0f
    }

    /** The HUD window is going away mid-gesture (the IME took the screen): drop held input. */
    fun cancelTouches() {
        if (activeId != MotionEvent.INVALID_POINTER_ID) {
            onPointer?.invoke(lastX, lastY, false)
            activeId = MotionEvent.INVALID_POINTER_ID
        }
        if (cursorPointer != MotionEvent.INVALID_POINTER_ID) {
            onPointer?.invoke(cursorX, cursorY, false)
            cursorPointer = MotionEvent.INVALID_POINTER_ID
        }
        scrollAccX = 0f
        scrollAccY = 0f
    }

    private fun finishLook(x: Float, y: Float) {
        HorizonLog.note("touch up (dragged=$dragged)")
        onPointer?.invoke(x, y, false)
        // Over the world, tapping is the gesture's job (place/attack/break/use) and is only run
        // when the Gesture switch is on; with it off a world tap acts on nothing. In a menu a tap
        // still clicks where it is.
        if (!dragged && cursorAllowed()) onTap?.invoke(x, y)
        activeId = MotionEvent.INVALID_POINTER_ID
        scrollAccX = 0f
        scrollAccY = 0f
    }

    /** Mouse mode: a drag moves the drawn pointer, a tap clicks where it is. */
    private fun cursorTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (cursorPointer != MotionEvent.INVALID_POINTER_ID) return true
                val index = event.actionIndex
                cursorPointer = event.getPointerId(index)
                downX = event.getX(index)
                downY = event.getY(index)
                lastX = downX
                lastY = downY
                scrollAccX = 0f
                scrollAccY = 0f
                if (!cursorPlaced && width > 0 && height > 0) {
                    cursorX = width / 2f
                    cursorY = height / 2f
                    cursorPlaced = true
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(cursorPointer)
                if (index < 0) return true
                val x = event.getX(index)
                val y = event.getY(index)
                val dx = (x - lastX) * pointerSpeed
                val dy = (y - lastY) * pointerSpeed
                lastX = x
                lastY = y
                if (dx != 0f || dy != 0f) {
                    cursorX = (cursorX + dx).coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
                    cursorY = (cursorY + dy).coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
                    invalidate()
                    onPointer?.invoke(cursorX, cursorY, true)
                    // With the pointer over a screen, dragging it also scrolls the screen.
                    emitScroll(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                if (event.getPointerId(index) != cursorPointer) return true
                onPointer?.invoke(cursorX, cursorY, false)
                if (abs(event.getX(index) - downX) <= slop &&
                    abs(event.getY(index) - downY) <= slop
                ) {
                    onTap?.invoke(cursorX, cursorY)
                }
                cursorPointer = MotionEvent.INVALID_POINTER_ID
                scrollAccX = 0f
                scrollAccY = 0f
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (cursorPointer != MotionEvent.INVALID_POINTER_ID) {
                    onPointer?.invoke(cursorX, cursorY, false)
                    cursorPointer = MotionEvent.INVALID_POINTER_ID
                }
                scrollAccX = 0f
                scrollAccY = 0f
                return true
            }
        }
        return false
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
