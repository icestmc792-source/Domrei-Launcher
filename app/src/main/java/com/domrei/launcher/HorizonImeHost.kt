package com.domrei.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.BaseInputConnection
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
 * Enter arrives as an editor action (not a newline character, which the game would filter out).
 * The editor keeps the whole field (composing text included) exactly as the keyboard sees it;
 * every edit is reported to the game as a diff, so a Backspace reaches the field once whatever
 * callbacks the keyboard used.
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

    /** Starts a new field: the game's field is empty, so the mirror is too. */
    fun resetBuffer() {
        muted = true
        try {
            setText("")
        } finally {
            muted = false
        }
        forwarded = ""
        loggedText = false
        loggedEnter = false
        lastDeleteSource = ""
        lastDeleteUptime = 0L
    }

    private var loggedText = false
    private var loggedEnter = false

    /**
     * The game's field as this editor has reported it. Every IME edit is applied to the editor
     * first and then diffed from this text, so one edit reaches the game exactly once whatever
     * callback (or pair of callbacks) the keyboard used to make it.
     */
    private var forwarded = ""

    /** The game's own text going into the editor (a reset) must not be reported back. */
    private var muted = false

    /** The last delete callback, to spot the second one a single key press can send. */
    private var lastDeleteSource = ""
    private var lastDeleteUptime = 0L

    private fun noteText(value: String) {
        if (loggedText) return
        loggedText = true
        HorizonLog.note("soft keyboard: committed text \"${value.take(24)}\"")
    }

    private fun noteEnter() {
        if (loggedEnter) return
        loggedEnter = true
        HorizonLog.note("soft keyboard: enter")
    }

    /**
     * Whether a delete callback is a new key press. Some IMEs send the same backspace through
     * two callbacks (`deleteSurroundingText` and `sendKeyEvent`), and Sogou sends one more when
     * the editor empties; honouring both deletes two characters. Repeats of one callback (a held
     * key) are much further apart than the two halves of one press.
     */
    private fun acceptsDelete(source: String): Boolean {
        val now = SystemClock.uptimeMillis()
        val gap = now - lastDeleteUptime
        val duplicate = if (source == lastDeleteSource) {
            gap < SAME_SOURCE_MILLIS
        } else {
            gap < CROSS_SOURCE_MILLIS
        }
        if (duplicate) {
            HorizonLog.note("soft keyboard: duplicate backspace from $source ignored")
            return false
        }
        lastDeleteSource = source
        lastDeleteUptime = now
        return true
    }

    /**
     * Reports the editor's text to the game as a diff from [forwarded]: characters removed from
     * the common prefix become backspaces, the rest becomes text. Text still being composed is
     * not part of the field yet and waits for the IME to commit it. This is the only place the
     * game's field is written.
     */
    private fun reportEdit() {
        if (muted) return
        val current = text.toString()
        val old = forwarded
        var prefix = 0
        val shorter = minOf(old.length, current.length)
        while (prefix < shorter && old[prefix] == current[prefix]) prefix++
        // A trailing composition is not committed; leave it in the editor, not the game.
        var end = current.length
        val composingStart = BaseInputConnection.getComposingSpanStart(text)
        val composingEnd = BaseInputConnection.getComposingSpanEnd(text)
        if (composingStart >= 0 && composingEnd > composingStart &&
            composingEnd == current.length
        ) {
            end = composingStart
        }
        if (prefix > end) prefix = end
        val removed = old.length - prefix
        val added = current.substring(prefix, end)
        if (removed == 0 && added.isEmpty()) return
        repeat(removed) { ring.backspace() }
        if (added.isNotEmpty()) {
            noteText(added)
            ring.text(added)
        }
        HorizonLog.note("soft keyboard edit: -$removed +${added.take(24)}")
        forwarded = current.substring(0, end)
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
                // A keyboard that commits a line break instead of using the action key: the
                // game reads Enter as a key, so send the parts around it as text and Enter.
                if (value.contains('\n')) {
                    val parts = value.split('\n')
                    parts.forEachIndexed { index, part ->
                        if (part.isNotEmpty()) {
                            super.commitText(part, 1)
                            reportEdit()
                        }
                        if (index < parts.lastIndex) {
                            noteEnter()
                            ring.enter()
                        }
                    }
                    return true
                }
                val ok = super.commitText(text, newCursorPosition)
                reportEdit()
                return ok
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                // Keep the editor's text and composing span exactly as the IME sees them. The
                // old code dropped composition, so the IME's idea of the text diverged from
                // ours and one Backspace could ask for two characters. reportEdit withholds a
                // trailing composition until commit.
                return super.setComposingText(text, newCursorPosition)
            }

            override fun setComposingRegion(start: Int, end: Int): Boolean =
                super.setComposingRegion(start, end)

            override fun finishComposingText(): Boolean {
                val ok = super.finishComposingText()
                reportEdit()
                return ok
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && !acceptsDelete("deleteSurroundingText")) return true
                HorizonLog.note(
                    "soft keyboard: deleteSurroundingText($beforeLength,$afterLength) " +
                        "len=${text.length}",
                )
                val ok = super.deleteSurroundingText(beforeLength, afterLength)
                reportEdit()
                return ok
            }

            // Gboard and other modern keyboards delete in Unicode code points; the plain
            // `deleteSurroundingText` override above never sees those.
            override fun deleteSurroundingTextInCodePoints(
                beforeLength: Int,
                afterLength: Int,
            ): Boolean {
                if (beforeLength > 0 && !acceptsDelete("deleteSurroundingTextInCodePoints")) {
                    return true
                }
                HorizonLog.note(
                    "soft keyboard: deleteSurroundingTextInCodePoints($beforeLength,$afterLength) " +
                        "len=${text.length}",
                )
                val ok = super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
                reportEdit()
                return ok
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_UP) return true
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DEL -> {
                        if (!acceptsDelete("key")) return true
                        HorizonLog.note(
                            "soft keyboard: KEYCODE_DEL repeat=${event.repeatCount} " +
                                "len=${text.length}",
                        )
                        val ok = super.sendKeyEvent(event)
                        reportEdit()
                        return ok
                    }
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        noteEnter()
                        ring.enter()
                        return true
                    }
                    // A keyboard that sends characters as key events: they edit the editor, and
                    // reportEdit forwards the difference. Modifiers and arrows have no text and
                    // stay out of the game, so the soft keyboard can type but never move the
                    // player or the game's selection.
                    else -> {
                        if (event.unicodeChar == 0) return true
                        val ok = super.sendKeyEvent(event)
                        reportEdit()
                        return ok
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
        /** The same callback twice for one press (both arrive in the same frame). */
        const val SAME_SOURCE_MILLIS = 30L
        /** Two different callbacks for one press can straddle the whole tap (down and up). */
        const val CROSS_SOURCE_MILLIS = 250L
    }
}
