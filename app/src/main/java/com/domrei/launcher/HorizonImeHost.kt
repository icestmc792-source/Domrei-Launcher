package com.domrei.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText

/**
 * Hosts the soft keyboard for Horizon's native client.
 *
 * The editor lives in the game window itself, not in a dialog. A focusable dialog takes window
 * focus away from `NativeActivity` every time the keyboard opens, and the client pauses on focus
 * loss: it saves and pauses the integrated server, and a focus change while a world is still
 * loading leaves it wedged (a frozen frame, with the client's log stopping right after "live
 * features ready"). A view in the game window gets the IME while the window keeps focus, so the
 * client never sees `WindowEvent::Focused(false)` — the same reason the Java engine's overlay can
 * type without pausing. The manifest's `adjustNothing` keeps the IME from resizing the native
 * surface, which the client would treat as a display change and rebuild its swapchain for.
 *
 * winit 0.30's Android backend never delivers `WindowEvent::Ime` — so a keyboard attached to the
 * native window would show but its text would reach nothing. This invisible view is the only
 * editable one: the IME connects to its [EditText], and every commit, delete and enter is
 * forwarded into the client's input ring. The touch HUD stays where it is underneath; the IME is
 * the system's own window and draws above it.
 */
internal class HorizonImeHost(
    private val activity: Activity,
    private val ring: HorizonInputRing,
) {
    private val edit = ImeEditText(activity, ring)

    /** The decor the editor currently lives in (the game window, or the HUD dialog). */
    private var host: ViewGroup? = null

    /**
     * Move the editor into [container]. The IME is layered above the window that owns the focused
     * editor, so hosting it in the HUD dialog puts the keyboard above the HUD instead of under it.
     */
    fun attachTo(container: ViewGroup?) {
        if (container == null) return
        if (edit.parent === container) {
            host = container
            return
        }
        (edit.parent as? ViewGroup)?.removeView(edit)
        host = container
        container.addView(edit, ViewGroup.LayoutParams(1, 1))
        edit.bringToFront()
    }

    /** Invalidates pending show retries when the keyboard is hidden again. */
    private var showGeneration = 0

    private fun inputMethodManager(): InputMethodManager? =
        activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    /**
     * Adds the editor to the game window once. Showing the keyboard afterwards only asks the IME
     * to appear: no window is added or removed, so the game window never loses focus.
     */
    private fun attach() {
        if (edit.parent != null) return
        // Overlay the game instead of resizing its window: the client owns the surface and
        // reconfigures its swapchain whenever the window size changes.
        activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        val decor = host ?: (activity.window.decorView as? ViewGroup) ?: return
        decor.addView(edit, ViewGroup.LayoutParams(1, 1))
        edit.bringToFront()
    }

    /** Shows the keyboard, or brings it back if it was already shown. */
    fun show() {
        attach()
        edit.resetBuffer()
        requestShow(++showGeneration, attempt = 0)
    }

    /**
     * Asks the IME to appear, retrying briefly: the first request can land before the window has
     * focus (and before a freshly attached editor is focusable). It stops as soon as the IME is
     * attached or [hide] runs, so a keyboard the player dismisses is not forced back up.
     */
    private fun requestShow(generation: Int, attempt: Int) {
        if (generation != showGeneration || edit.parent == null) return
        if (attempt > 0 && inputMethodManager()?.isActive(edit) == true) return
        if (attempt >= IME_ATTEMPTS) {
            // A window that took its surface can still host an input connection, but that is worth
            // confirming on a device: if the IME never attaches, this line is the only trace and
            // the editor has to move back to a window of its own.
            if (inputMethodManager()?.isActive(edit) != true) {
                HorizonLog.note("soft keyboard did not attach to the game window")
            }
            return
        }
        edit.post {
            if (generation != showGeneration) return@post
            edit.requestFocus()
            inputMethodManager()?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
            edit.postDelayed({ requestShow(generation, attempt + 1) }, IME_RETRY_MILLIS)
        }
    }

    /** Hides the keyboard. The game window keeps focus throughout, so the client never pauses. */
    fun hide() {
        showGeneration++
        if (edit.isAttachedToWindow) {
            inputMethodManager()?.hideSoftInputFromWindow(edit.windowToken, 0)
        }
        edit.clearFocus()
    }

    fun dismiss() {
        hide()
        (edit.parent as? ViewGroup)?.removeView(edit)
    }

    private companion object {
        /** Show attempts (about a second) before the IME is assumed not to attach at all. */
        const val IME_ATTEMPTS = 4
        const val IME_RETRY_MILLIS = 300L
    }
}

/**
 * The editable view the IME talks to. It is transparent and one pixel square; its only job is to
 * turn an `InputConnection` into ring events, since the native surface has no editor of its own.
 *
 * The native side treats Enter and Backspace as keys, so this is a single-line "action" editor:
 * Enter arrives as an editor action (not a newline character, which the game would filter out),
 * and the buffer is kept in sync with the IME so it knows there is text to delete.
 */
private class ImeEditText(context: Context, private val ring: HorizonInputRing) : EditText(context) {
    init {
        background = null
        setTextColor(Color.TRANSPARENT)
        isCursorVisible = false
        alpha = 0f
        isFocusable = true
        isFocusableInTouchMode = true
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_GO or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
    }

    /** Starts a new field: the old text must not decide whether the keyboard can delete. */
    fun resetBuffer() {
        setText("")
        loggedText = false
        loggedDelete = false
        loggedEnter = false
    }

    private var loggedText = false
    private var loggedDelete = false
    private var loggedEnter = false

    private fun noteText(value: String) {
        if (loggedText) return
        loggedText = true
        HorizonLog.note("soft keyboard: committed text \"${value.take(24)}\"")
    }

    private fun noteDelete() {
        if (loggedDelete) return
        loggedDelete = true
        HorizonLog.note("soft keyboard: backspace")
    }

    private fun noteEnter() {
        if (loggedEnter) return
        loggedEnter = true
        HorizonLog.note("soft keyboard: enter")
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions =
            outAttrs.imeOptions or EditorInfo.IME_ACTION_GO or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val value = text?.toString().orEmpty()
                if (value.isNotEmpty()) {
                    noteText(value)
                    // A newline is Enter, which the game reads as a key, not as text.
                    val parts = value.split('\n')
                    parts.forEachIndexed { index, part ->
                        if (part.isNotEmpty()) ring.text(part)
                        if (index < parts.lastIndex) {
                            noteEnter()
                            ring.enter()
                        }
                    }
                }
                // Keep the editor's own text in sync: the IME decides whether Backspace sends a
                // delete from what the editor reports before the cursor.
                return super.commitText(text, newCursorPosition)
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                // The editor's buffer mirrors only what the game has received. Composing text is
                // not sent (the native screen has no preedit), so it must not enter the buffer:
                // otherwise the IME would offer a Backspace for text the game never got, and that
                // Backspace would delete the wrong character. The final commit carries the word.
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                val count = beforeLength.coerceAtLeast(0)
                if (count > 0) noteDelete()
                repeat(count) { ring.backspace() }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            // Gboard and other modern keyboards delete in Unicode code points; the plain
            // `deleteSurroundingText` override above never sees those.
            override fun deleteSurroundingTextInCodePoints(
                beforeLength: Int,
                afterLength: Int,
            ): Boolean {
                val count = beforeLength.coerceAtLeast(0)
                if (count > 0) noteDelete()
                repeat(count) { ring.backspace() }
                return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_UP) return true
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DEL -> {
                        noteDelete()
                        ring.backspace()
                        return super.sendKeyEvent(event)
                    }
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        noteEnter()
                        ring.enter()
                        return true
                    }
                    // A keyboard that sends characters as key events: they are text, never game
                    // keys, so the soft keyboard can type but cannot make the player walk.
                    else -> {
                        val code = event.unicodeChar
                        if (code != 0) {
                            val text = String(Character.toChars(code))
                            noteText(text)
                            ring.text(text)
                            return super.sendKeyEvent(event)
                        }
                        // Modifiers, arrows, function keys: consumed, never forwarded.
                        return true
                    }
                }
            }

            override fun performEditorAction(editorAction: Int): Boolean {
                noteEnter()
                ring.enter()
                return true
            }
        }
    }
}
