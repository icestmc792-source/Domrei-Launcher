package com.domrei.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * The touch HUD's root. A touch its children (the controls and the sidebar) do not take — an empty
 * part of the screen — becomes a camera drag, or a tap becomes a click.
 *
 * The Java engine gets this from its game surface under the overlay (`handleSurfaceTouchEvent`);
 * Horizon's native client has no Java surface of its own, so this root supplies the same behaviour:
 * drag anywhere to look, tap to click a menu.
 *
 * With the sidebar's mouse option on, the same touch instead drives a visible pointer: dragging
 * moves it, and a tap clicks where it is. That is what a launcher without a mouse needs on screens
 * whose widgets are drawn by the game.
 *
 * Touch dispatch is explicit rather than Android's split motion: Android assigns every new pointer
 * to whichever full-screen child owns the first one, which makes "one finger on a button, the other
 * looking around" fail in one of the two press orders. Each pointer is routed once here — sidebar,
 * control child or look — and receives its own single-pointer event stream.
 */
internal class HorizonTouchRoot(context: Context) : FrameLayout(context) {
    /** An empty-screen touch moved. Absolute position in the view's pixels, and whether it is down. */
    var onPointer: ((x: Float, y: Float, down: Boolean) -> Unit)? = null

    /** An empty-screen tap ended without a drag: a click at this position. */
    var onTap: ((x: Float, y: Float) -> Unit)? = null

    /** An empty-screen drag moved by this much since the previous one: camera look. */
    var onLook: ((dx: Float, dy: Float) -> Unit)? = null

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

    /** Where a pointer went on DOWN: a control/sidebar leaf or empty space. */
    private class PointerTarget(
        val view: View?,
        val cursor: Boolean,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
    )

    private class Hit(val view: View, val offsetX: Float, val offsetY: Float)

    private val targets = HashMap<Int, PointerTarget>()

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

    private val cursorBitmap: Bitmap? by lazy {
        BitmapFactory.decodeResource(resources, R.drawable.mouse_cursor)
    }
    private val cursorWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
    }
    private val cursorBlack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = PorterDuffColorFilter(Color.BLACK, PorterDuff.Mode.SRC_IN)
    }
    private val cursorDest = RectF()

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
        val bitmap = cursorBitmap ?: return
        val height = dp(24f)
        val width = height * bitmap.width / bitmap.height
        cursorDest.set(cursorX, cursorY, cursorX + width, cursorY + height)
        // A white body with a black outline: the downloaded shape is a dark arrow, and this keeps
        // it visible on both the dark menus and bright worlds.
        val outline = dp(1.1f)
        for (dx in -1..1) {
            for (dy in -1..1) {
                if (dx == 0 && dy == 0) continue
                canvas.save()
                canvas.translate(dx * outline, dy * outline)
                canvas.drawBitmap(bitmap, null, cursorDest, cursorBlack)
                canvas.restore()
            }
        }
        canvas.drawBitmap(bitmap, null, cursorDest, cursorWhite)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                val hit = findLeaf(event, index)
                if (hit != null) {
                    targets[id] = PointerTarget(hit.view, false, hit.offsetX, hit.offsetY)
                } else {
                    val cursor = mouseMode && cursorAllowed()
                    targets[id] = PointerTarget(null, cursor)
                    val single = single(event, index, MotionEvent.ACTION_DOWN)
                    if (cursor) {
                        if (cursorPointer == MotionEvent.INVALID_POINTER_ID) {
                            cursorPointer = id
                            pointerTouch(single)
                        }
                    } else if (activeId == MotionEvent.INVALID_POINTER_ID) {
                        activeId = id
                        lastX = single.x
                        lastY = single.y
                        dragged = false
                        HorizonLog.note("touch down at ${single.x.toInt()},${single.y.toInt()}")
                        onPointer?.invoke(single.x, single.y, true)
                    }
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val target = targets[event.getPointerId(i)] ?: continue
                    val view = target.view
                    if (view != null) {
                        view.dispatchTouchEvent(
                            singleAt(
                                event,
                                MotionEvent.ACTION_MOVE,
                                event.getX(i) - target.offsetX,
                                event.getY(i) - target.offsetY,
                            ),
                        )
                        continue
                    }
                    val single = single(event, i, MotionEvent.ACTION_MOVE)
                    if (target.cursor) {
                        if (event.getPointerId(i) == cursorPointer) pointerTouch(single)
                    } else if (event.getPointerId(i) == activeId) {
                        val x = single.x
                        val y = single.y
                        if (!dragged && (abs(x - lastX) > slop || abs(y - lastY) > slop)) {
                            dragged = true
                        }
                        if (dragged) {
                            onLook?.invoke(x - lastX, y - lastY)
                            onPointer?.invoke(x, y, true)
                        }
                        lastX = x
                        lastY = y
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                val target = targets.remove(id)
                if (target != null) {
                    val view = target.view
                    if (view != null) {
                        view.dispatchTouchEvent(
                            singleAt(
                                event,
                                MotionEvent.ACTION_UP,
                                event.getX(index) - target.offsetX,
                                event.getY(index) - target.offsetY,
                            ),
                        )
                    } else if (target.cursor) {
                        val single = single(event, index, MotionEvent.ACTION_UP)
                        if (id == cursorPointer) {
                            pointerTouch(single)
                            cursorPointer = MotionEvent.INVALID_POINTER_ID
                        }
                    } else if (id == activeId) {
                        finishLook(event.getX(index), event.getY(index))
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                for ((id, target) in targets) {
                    val view = target.view ?: continue
                    val index = event.findPointerIndex(id)
                    if (index >= 0) {
                        view.dispatchTouchEvent(
                            singleAt(
                                event,
                                MotionEvent.ACTION_CANCEL,
                                event.getX(index) - target.offsetX,
                                event.getY(index) - target.offsetY,
                            ),
                        )
                    }
                }
                if (activeId != MotionEvent.INVALID_POINTER_ID) {
                    onPointer?.invoke(lastX, lastY, false)
                    activeId = MotionEvent.INVALID_POINTER_ID
                }
                if (cursorPointer != MotionEvent.INVALID_POINTER_ID) {
                    onPointer?.invoke(cursorX, cursorY, false)
                    cursorPointer = MotionEvent.INVALID_POINTER_ID
                }
                targets.clear()
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /**
     * The deepest view under the pointer that takes a DOWN — a control button, the dpad, the
     * joystick or a sidebar widget. Every finger gets its own leaf so simultaneous presses cannot
     * share one pointer id in the full-screen overlay.
     */
    private fun findLeaf(event: MotionEvent, index: Int): Hit? {
        val x = event.getX(index)
        val y = event.getY(index)
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i)
            findLeafIn(child, x - child.left, y - child.top, event, child.left.toFloat(), child.top.toFloat(), index)
                ?.let { return it }
        }
        return null
    }

    private fun findLeafIn(
        view: View,
        x: Float,
        y: Float,
        event: MotionEvent,
        offsetX: Float,
        offsetY: Float,
        index: Int,
    ): Hit? {
        if (view.visibility != VISIBLE || view.width <= 0 || view.height <= 0) return null
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                findLeafIn(
                    child,
                    x - child.left,
                    y - child.top,
                    event,
                    offsetX + child.left,
                    offsetY + child.top,
                    index,
                )?.let { return it }
            }
            return null
        }
        if (x < 0f || y < 0f || x >= view.width || y >= view.height) return null
        val down = singleAt(event, MotionEvent.ACTION_DOWN, x, y)
        return if (view.dispatchTouchEvent(down)) Hit(view, offsetX, offsetY) else null
    }

    /** The HUD window is going away mid-gesture (the IME took the screen): drop held input. */
    fun cancelTouches() {
        targets.clear()
        if (activeId != MotionEvent.INVALID_POINTER_ID) {
            onPointer?.invoke(lastX, lastY, false)
            activeId = MotionEvent.INVALID_POINTER_ID
        }
        if (cursorPointer != MotionEvent.INVALID_POINTER_ID) {
            onPointer?.invoke(cursorX, cursorY, false)
            cursorPointer = MotionEvent.INVALID_POINTER_ID
        }
    }

    /** One pointer at a given local point, for a single target view. */
    private fun singleAt(event: MotionEvent, action: Int, x: Float, y: Float): MotionEvent =
        MotionEvent.obtain(event.downTime, event.eventTime, action, x, y, event.metaState)

    /** One pointer as a plain single-pointer event in screen coordinates (look/cursor). */
    private fun single(event: MotionEvent, index: Int, action: Int): MotionEvent =
        singleAt(event, action, event.getX(index), event.getY(index))

    private fun finishLook(x: Float, y: Float) {
        HorizonLog.note("touch up (dragged=$dragged)")
        onPointer?.invoke(x, y, false)
        // The drawn pointer belongs to screens. Over the world the same drag turns the camera,
        // even with the mouse option on: the client hides the pointer there (`cursorAllowed`).
        if (!dragged) onTap?.invoke(x, y)
        activeId = MotionEvent.INVALID_POINTER_ID
    }

    /** Mouse mode: a drag moves the drawn pointer, a tap clicks where it is. */
    private fun pointerTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                if (!cursorPlaced && width > 0 && height > 0) {
                    cursorX = width / 2f
                    cursorY = height / 2f
                    cursorPlaced = true
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.x - lastX) * pointerSpeed
                val dy = (event.y - lastY) * pointerSpeed
                lastX = event.x
                lastY = event.y
                if (dx != 0f || dy != 0f) {
                    cursorX = (cursorX + dx).coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
                    cursorY = (cursorY + dy).coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
                    invalidate()
                    onPointer?.invoke(cursorX, cursorY, true)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                onPointer?.invoke(cursorX, cursorY, false)
                if (abs(event.x - downX) <= slop && abs(event.y - downY) <= slop) {
                    onTap?.invoke(cursorX, cursorY)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
