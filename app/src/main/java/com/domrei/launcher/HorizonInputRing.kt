package com.domrei.launcher

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * The touch HUD's input to Horizon's native client.
 *
 * A small memory-mapped ring, the same shape the Java engine's input bridge uses: a write index,
 * a read index the native side advances, and fixed-size event slots. The client maps the same
 * file (`HORIZON_INPUT_FILE`) and feeds each event into the running game, so a virtual button is
 * a real key press and a look drag is real mouse motion.
 *
 * Slots are 24 bytes: `type, p1, p2, p3, f1, f2`. Types: 1 look/drag (`f1`,`f2` are the pixel
 * delta), 2 mouse button (`p1` button, `p2` pressed), 3 key (`p1` GLFW key code, `p3` pressed),
 * 4 pointer (`f1`,`f2` absolute position, `p1` down), 5 text, 6 scroll (`f1`,`f2` wheel steps,
 * fractional for touch drags).
 */
internal class HorizonInputRing(file: File) {
    private val buffer: MappedByteBuffer
    private val lock = Any()

    init {
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(SIZE)
            buffer = raf.channel.map(FileChannel.MapMode.READ_WRITE, 0, SIZE).apply {
                order(ByteOrder.LITTLE_ENDIAN)
            }
        }
        // A reader maps the same file and starts at index 0, so the indices must start at 0 too;
        // a file that outlived a session would otherwise replay its events into the new game.
        buffer.putInt(WRITE_INDEX, 0)
        buffer.putInt(READ_INDEX, 0)
        buffer.putInt(IME_INDEX, 0)
        buffer.putInt(GUI_INDEX, 0)
        HorizonLog.note("input ring ready: ${file.absolutePath}")
    }

    private var loggedWrites = 0

    fun key(glfwKeyCode: Int, pressed: Boolean) {
        if (glfwKeyCode == 0) return
        write(TYPE_KEY, glfwKeyCode, 0, if (pressed) 1 else 0, 0f, 0f)
    }

    fun mouseButton(index: Int, pressed: Boolean) =
        write(TYPE_MOUSE, index, if (pressed) 1 else 0, 0, 0f, 0f)

    fun look(dx: Float, dy: Float) = write(TYPE_LOOK, 0, 0, 0, dx, dy)

    /**
     * A menu scroll: `f1`,`f2` are wheel steps, whole for a mouse wheel and a fraction of one for a
     * touch drag (a phone has no notches: the screen moves with the finger).
     */
    fun scroll(dx: Float, dy: Float) = write(TYPE_SCROLL, 0, 0, 0, dx, dy)

    /** An empty-screen touch: an absolute position the game turns from or points with. */
    fun pointer(x: Float, y: Float, down: Boolean) =
        write(TYPE_POINTER, if (down) 1 else 0, 0, 0, x, y)

    /**
     * Text the soft keyboard committed, as UTF-8 in one or more slots.
     *
     * A slot carries [TEXT_BYTES] bytes after its type; longer text is split without breaking a
     * codepoint. The client joins the pieces into the focused text box.
     */
    fun text(value: String) {
        if (value.isEmpty()) return
        val bytes = value.toByteArray(Charsets.UTF_8)
        var start = 0
        while (start < bytes.size) {
            var end = minOf(start + TEXT_BYTES, bytes.size)
            // Do not cut a multi-byte sequence in half: a continuation byte is 10xxxxxx.
            while (end < bytes.size && (bytes[end].toInt() and 0xC0) == 0x80) end--
            if (end == start) end = minOf(start + TEXT_BYTES, bytes.size)
            writeText(bytes, start, end)
            start = end
        }
    }

    /** The keyboard's backspace (GLFW `backspace`). */
    fun backspace() {
        key(GLFW_BACKSPACE, true)
        key(GLFW_BACKSPACE, false)
    }

    /** The keyboard's enter/done (GLFW `enter`). */
    fun enter() {
        key(GLFW_ENTER, true)
        key(GLFW_ENTER, false)
    }

    /** Whether the client's focused text field is asking for the soft keyboard. */
    fun imeWanted(): Boolean = runCatching { buffer.getInt(IME_INDEX) != 0 }.getOrDefault(false)

    /** Whether a screen is open: the drawn pointer belongs to menus, not to gameplay. */
    fun guiWanted(): Boolean = runCatching { buffer.getInt(GUI_INDEX) != 2 }.getOrDefault(true)

    private fun writeText(bytes: ByteArray, start: Int, end: Int) {
        synchronized(lock) {
            val write = buffer.getInt(WRITE_INDEX)
            val read = buffer.getInt(READ_INDEX)
            if (write - read >= CAPACITY) return
            val slot = SLOTS + (write and MASK) * STRIDE
            buffer.putInt(slot, TYPE_TEXT)
            var offset = TYPE_BYTES
            for (i in start until end) {
                buffer.put(slot + offset, bytes[i])
                offset++
            }
            // Zero the rest of the payload so the reader never sees stale bytes.
            while (offset < STRIDE) {
                buffer.put(slot + offset, 0)
                offset++
            }
            buffer.putInt(WRITE_INDEX, write + 1)
        }
    }

    private fun write(type: Int, p1: Int, p2: Int, p3: Int, f1: Float, f2: Float) {
        synchronized(lock) {
            val write = buffer.getInt(WRITE_INDEX)
            val read = buffer.getInt(READ_INDEX)
            // A full ring drops the event rather than overwriting one the game has not seen.
            if (write - read >= CAPACITY) return
            val slot = SLOTS + (write and MASK) * STRIDE
            buffer.putInt(slot, type)
            buffer.putInt(slot + 4, p1)
            buffer.putInt(slot + 8, p2)
            buffer.putInt(slot + 12, p3)
            buffer.putFloat(slot + 16, f1)
            buffer.putFloat(slot + 20, f2)
            // The slot is written before its index, which is what the reader trusts.
            buffer.putInt(WRITE_INDEX, write + 1)
            if (loggedWrites++ < 12) {
                HorizonLog.note("input ring write ${write + 1} (type $type)")
            }
        }
    }

    private companion object {
        const val SIZE = 4096L
        const val WRITE_INDEX = 0
        const val READ_INDEX = 4
        const val IME_INDEX = 8
        const val GUI_INDEX = 12
        const val SLOTS = 64
        const val STRIDE = 24
        const val CAPACITY = 32
        const val MASK = CAPACITY - 1
        const val TYPE_LOOK = 1
        const val TYPE_MOUSE = 2
        const val TYPE_KEY = 3
        const val TYPE_POINTER = 4
        const val TYPE_TEXT = 5
        const val TYPE_SCROLL = 6
        /** Bytes a text slot carries after its type, up to the 24-byte slot end. */
        const val TYPE_BYTES = 4
        const val TEXT_BYTES = STRIDE - TYPE_BYTES
        const val GLFW_ENTER = 257
        const val GLFW_BACKSPACE = 259
    }
}
