package com.domrei.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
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
 * focus away from `NativeActivity` every time the keyboard opens, and the client reacts to the
 * focus loss by dropping the text field — the keyboard then closes a few milliseconds after it
 * appears. A view in the activity window gets the IME while the window keeps focus, so the client
 * never sees `WindowEvent::Focused(false)`. The HUD stays full screen underneath; the system
 * keyboard is layered above it (`FLAG_ALT_FOCUSABLE_IM` on the HUD window), so no resize or pan
 * happens while typing.
 *
 * winit 0.30's Android backend never delivers `WindowEvent::Ime` — so a keyboard attached to the
 * native window would show but its text would reach nothing. This invisible view is the only
 * editable one: the IME connects to its [EditText], and every commit, delete and enter is
 * forwarded into the client's input ring.
 */
internal class HorizonImeHost(
    private val activity: Activity,
    private val ring: HorizonInputRing,
) {
    private val edit = ImeEditText(activity, ring)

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
        val decor = activity.window.decorView as? ViewGroup ?: return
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
            if (inputMethodManager()?.isActive(edit) != true) {
                HorizonLog.note("soft keyboard did not attach")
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

    /** Whether the system IME is currently attached to our editor. */
    fun isActive(): Boolean = inputMethodManager()?.isActive(edit) == true

    /** Re-assert the keyboard while the game still wants it, without clearing its buffer. */
    fun ensureShown() {
        if (isActive()) return
        attach()
        edit.requestFocus()
        inputMethodManager()?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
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
        loggedEnter = false
        lastDeleteUptime = 0L
    }

    private var loggedText = false
    private var loggedEnter = false

    /**
     * When the last backspace went to the game. One on-screen key press reaches an editor as
     * both `sendKeyEvent(KEYCODE_DEL)` and `deleteSurroundingText(1, 0)` on some keyboards;
     * forwarding both deletes two characters. A held key repeats far slower than this window.
     */
    private var lastDeleteUptime = 0L

    private fun noteText(value: String) {
        if (loggedText) return
        loggedText = true
        HorizonLog.note("soft keyboard: committed text \"${value.take(24)}\"")
    }

    private fun noteDelete(source: String, sent: Boolean) {
        HorizonLog.note(
            "soft keyboard: backspace from $source (${if (sent) "sent" else "duplicate ignored"})",
        )
    }

    /** Forwards one logical backspace, dropping a second callback for the same key press. */
    private fun forwardDeletes(source: String, count: Int) {
        if (count <= 0) return
        val now = SystemClock.uptimeMillis()
        if (now - lastDeleteUptime < DELETE_DUPLICATE_MILLIS) {
            noteDelete(source, sent = false)
            return
        }
        lastDeleteUptime = now
        noteDelete(source, sent = true)
        repeat(count) { ring.backspace() }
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
                forwardDeletes("deleteSurroundingText", beforeLength.coerceAtLeast(0))
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            // Gboard and other modern keyboards delete in Unicode code points; the plain
            // `deleteSurroundingText` override above never sees those.
            override fun deleteSurroundingTextInCodePoints(
                beforeLength: Int,
                afterLength: Int,
            ): Boolean {
                forwardDeletes("deleteSurroundingTextInCodePoints", beforeLength.coerceAtLeast(0))
                return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_UP) return true
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DEL -> {
                        forwardDeletes("key", 1)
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

    private companion object {
        /** Two callbacks for one backspace arrive together; a held key repeats every ~50 ms. */
        const val DELETE_DUPLICATE_MILLIS = 25L
    }
}
