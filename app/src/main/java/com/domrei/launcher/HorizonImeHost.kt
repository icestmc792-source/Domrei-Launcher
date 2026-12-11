package com.domrei.launcher

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.view.Gravity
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
 * The editor lives in a dedicated 1×1, transparent, focusable dialog that is shown **after** the
 * HUD dialog. Android layers the IME above the window that owns the focused editor, so this puts
 * the keyboard above the HUD while the HUD stays visible. The dialog is not touchable, so it never
 * steals a tap from the HUD or the game.
 *
 * winit 0.30's Android backend never delivers `WindowEvent::Ime` — so a keyboard attached to the
 * native window would show but its text would reach nothing. This editor is the only editable
 * view: the IME connects to it, and every commit, delete and enter is forwarded into the client's
 * input ring.
 */
internal class HorizonImeHost(
    private val activity: Activity,
    private val ring: HorizonInputRing,
) {
    private val edit = ImeEditText(activity, ring)
    private var dialog: Dialog? = null

    /** Invalidates pending show retries when the keyboard is hidden again. */
    private var showGeneration = 0

    private fun inputMethodManager(): InputMethodManager? =
        activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    /** The topmost focusable window the IME attaches to; shown after the HUD. */
    private fun createDialog(): Dialog {
        dialog?.let { return it }
        val created = Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        created.setContentView(edit, ViewGroup.LayoutParams(1, 1))
        created.setCancelable(false)
        created.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            )
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            setGravity(Gravity.TOP or Gravity.START)
            setLayout(1, 1)
        }
        dialog = created
        return created
    }

    /** Shows the keyboard, or brings it back if it was already shown. */
    fun show() {
        val window = createDialog()
        if (!window.isShowing) window.show()
        edit.resetBuffer()
        requestShow(++showGeneration, attempt = 0)
    }

    /**
     * Asks the IME to appear, retrying briefly: the first request can land before the window has
     * focus. It stops as soon as the IME is attached or [hide] runs, so a keyboard the player
     * dismisses is not forced back up.
     */
    private fun requestShow(generation: Int, attempt: Int) {
        if (generation != showGeneration || dialog?.isShowing != true) return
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
        if (dialog?.isShowing != true) {
            show()
            return
        }
        edit.requestFocus()
        inputMethodManager()?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
    }

    /**
     * Hides the keyboard. The dialog window and its editor stay alive: dismissing it would leave
     * the editor parented to a dead window, and the next open would crash trying to re-attach it.
     */
    fun hide() {
        showGeneration++
        inputMethodManager()?.hideSoftInputFromWindow(edit.windowToken, 0)
        edit.clearFocus()
        dialog?.hide()
    }

    /** Removes the window for good (activity teardown). */
    fun dismiss() {
        hide()
        dialog?.dismiss()
        dialog = null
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
