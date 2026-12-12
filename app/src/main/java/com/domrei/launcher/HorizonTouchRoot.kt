package com.domrei.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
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

    /**
     * A menu drag scrolled by this many pixels (horizontal, vertical); positive is content-moving
     * (dragging down reveals what is above). The client turns a fraction of a wheel line into a
     * matching number of list pixels, so the content follows the finger instead of jumping a row.
     */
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

    private var cursorX = 0f
    private var cursorY = 0f
    private var cursorPlaced = false

    /**
     * The finger has moved past the touch slop since it went down, so the drag counts as a scroll
     * now rather than a wobble around the tap point. [cursorTouch] keeps the pointer still until
     * then: a tap lands exactly where it was aimed, and the start of a straight drag is not lost.
     */
    private var cursorDragged = false

    /** The fingers scrolling a menu, by pointer id (one may be lifting while another scrolls on). */
    private val scrollTouches = HashMap<Int, ScrollTouch>()

    /** The finger's velocity over the last moments of a menu drag, for the fling after it lifts. */
    private val samples = ArrayList<Sample>(8)
    private var flingX = 0f
    private var flingY = 0f
    private var flingPosted = false
    private val flingTick = object : Runnable {
        override fun run() {
            // One frame at 60 Hz. The velocity decays like a list's (0.95 a frame) and the fling
            // stops below a slow drift, so it never runs off on its own.
            flingX *= 0.95f
            flingY *= 0.95f
            val dx = flingX / 60f
            val dy = flingY / 60f
            if (abs(flingX) < 30f && abs(flingY) < 30f) {
                flingX = 0f
                flingY = 0f
                flingPosted = false
                return
            }
            onScroll?.invoke(dx, dy)
            postOnAnimationDelayed(this, 16)
        }
    }

    private class Sample(val time: Long, val x: Float, val y: Float)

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

    override fun onDetachedFromWindow() {
        stopFling()
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!mouseMode || !cursorAllowed()) return
        val drawable = cursorDrawable ?: return
        // The arrow has its own dark outline, so it is drawn once, at whole pixels: crisp on every
        // density, and its tip is the pointer position.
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
                if (menu) {
                    // A menu: every finger dragging the list is its own scroll, so a second thumb
                    // scrolls on while the first stays down.
                    scrollTouches[id] = ScrollTouch(
                        x = event.getX(index),
                        y = event.getY(index),
                        time = event.eventTime,
                    )
                    stopFling()
                    return true
                }
                if (activeId == MotionEvent.INVALID_POINTER_ID) {
                    activeId = id
                    lastX = event.getX(index)
                    lastY = event.getY(index)
                    downX = lastX
                    downY = lastY
                    dragged = false
                    stopFling()
                    HorizonLog.note("touch down at ${lastX.toInt()},${lastY.toInt()}")
                    onPointer?.invoke(lastX, lastY, true)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (menu) {
                    scrollMove(event)
                    return true
                }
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
                    if (!gesture || dragged) {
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
                val id = event.getPointerId(index)
                if (menu) {
                    val touch = scrollTouches.remove(id)
                    if (touch != null && touch.flung) startFling(touch)
                    return true
                }
                if (id == activeId) {
                    finishLook(event.getX(index), event.getY(index))
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (activeId != MotionEvent.INVALID_POINTER_ID) {
                    onPointer?.invoke(lastX, lastY, false)
                    activeId = MotionEvent.INVALID_POINTER_ID
                }
                scrollTouches.clear()
                samples.clear()
                return true
            }
        }
        return false
    }

    /** One finger scrolling a menu: where it last was, and whether it dragged (so it flings). */
    private class ScrollTouch(var x: Float, var y: Float, var time: Long, var flung: Boolean = false)

    /**
     * Every menu finger that dragged. A split stream carries only the finger that came down later,
     * so the same finger can appear in several `ACTION_MOVE`s (one per stream), which still sum
     * up to its true movement because each step is measured from where it was left.
     */
    private fun scrollMove(event: MotionEvent) {
        for (index in 0 until event.pointerCount) {
            val touch = scrollTouches[event.getPointerId(index)] ?: continue
            val x = event.getX(index)
            val y = event.getY(index)
            val dx = x - touch.x
            val dy = y - touch.y
            touch.x = x
            touch.y = y
            touch.time = event.eventTime
            if (dx != 0f || dy != 0f) {
                // Every pixel goes at once, so the content follows the finger instead of
                // jumping a row after it has travelled a wheel notch.
                onScroll?.invoke(dx, dy)
                addSample(event.eventTime, x, y)
                touch.flung = true
            }
        }
    }

    /**
     * The HUD window is going away mid-gesture (the IME took the screen): drop held input.
     * A fling stops, because a pointer down or a resize cancels a list's motion in Android.
     */
    fun cancelTouches() {
        if (activeId != MotionEvent.INVALID_POINTER_ID) {
            onPointer?.invoke(lastX, lastY, false)
            activeId = MotionEvent.INVALID_POINTER_ID
        }
        if (cursorPointer != MotionEvent.INVALID_POINTER_ID) {
            onPointer?.invoke(cursorX, cursorY, false)
            cursorPointer = MotionEvent.INVALID_POINTER_ID
        }
        scrollTouches.clear()
        samples.clear()
        stopFling()
    }

    private fun finishLook(x: Float, y: Float) {
        HorizonLog.note("touch up (dragged=$dragged)")
        onPointer?.invoke(x, y, false)
        // Over the world, tapping is the gesture's job (place/attack/break/use) and is only run
        // when the Gesture switch is on; with it off a world tap acts on nothing. In a menu a tap
        // still clicks where it is.
        if (!dragged && cursorAllowed()) onTap?.invoke(x, y)
        activeId = MotionEvent.INVALID_POINTER_ID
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
                cursorDragged = false
                stopFling()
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
                if (!cursorDragged && (abs(x - downX) > slop || abs(y - downY) > slop)) {
                    cursorDragged = true
                }
                // A drag that scrolls a list holds the pointer still: the rows follow the finger,
                // and the pointer must not slide the list's buttons while it moves.
                if (!cursorDragged) {
                    lastX = x
                    lastY = y
                    return true
                }
                val dx = (x - lastX) * pointerSpeed
                val dy = (y - lastY) * pointerSpeed
                lastX = x
                lastY = y
                if (dx != 0f || dy != 0f) {
                    cursorX = (cursorX + dx).coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
                    cursorY = (cursorY + dy).coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
                    invalidate()
                    onPointer?.invoke(cursorX, cursorY, true)
                    // The pointer stays where it is, so dragging it over a screen scrolls the
                    // screen without also dragging whatever the pointer happens to touch.
                    onScroll?.invoke(dx, dy)
                    addSample(event.eventTime, x, y)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                if (event.getPointerId(index) != cursorPointer) return true
                onPointer?.invoke(cursorX, cursorY, false)
                if (!cursorDragged) {
                    onTap?.invoke(cursorX, cursorY)
                } else {
                    // Dragging the pointer scrolls; the list then carries on like a finger's.
                    startFling(ScrollTouch(0f, 0f, event.eventTime))
                }
                cursorPointer = MotionEvent.INVALID_POINTER_ID
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (cursorPointer != MotionEvent.INVALID_POINTER_ID) {
                    onPointer?.invoke(cursorX, cursorY, false)
                    cursorPointer = MotionEvent.INVALID_POINTER_ID
                }
                scrollTouches.clear()
                samples.clear()
                return true
            }
        }
        return false
    }

    /** Keeps the last few finger positions: the fling reads the speed from them, not the last gap. */
    private fun addSample(time: Long, x: Float, y: Float) {
        samples.add(Sample(time, x, y))
        // Only the last 220 ms can be read for the 80 ms window above.
        while (samples.size > 8 && time - samples.first().time > 220) samples.removeAt(0)
        while (samples.size > 40) samples.removeAt(0)
    }

    /**
     * Carries the scroll on after the finger lifts, like a list's fling. The speed comes from the
     * samples over the last 80 ms so a single slow final move cannot stall or launch it. Only a
     * finger that scrolled a menu flings; a pointer drag does not.
     */
    private fun startFling(touch: ScrollTouch) {
        val recent = samples.filter { it.time <= touch.time }
        val newest = recent.lastOrNull() ?: return
        val oldest = recent.firstOrNull { newest.time - it.time <= 80 } ?: recent.first()
        val dt = (newest.time - oldest.time) / 1000f
        if (dt <= 0f) return
        flingX = (newest.x - oldest.x) / dt * FLING_GAIN
        flingY = (newest.y - oldest.y) / dt * FLING_GAIN
        samples.clear()
        if (abs(flingX) < 120f && abs(flingY) < 120f) return
        if (!flingPosted) {
            flingPosted = true
            postOnAnimation(flingTick)
        }
    }

    private fun stopFling() {
        if (flingPosted) {
            removeCallbacks(flingTick)
            flingPosted = false
        }
        flingX = 0f
        flingY = 0f
        samples.clear()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private companion object {
        /** Keep 20 % of the finger's speed: a list flings, it does not run away. */
        const val FLING_GAIN = 0.2f
    }
}
