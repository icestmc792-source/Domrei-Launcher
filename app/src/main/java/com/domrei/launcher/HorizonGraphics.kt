package com.domrei.launcher

import android.content.Context
import java.io.File

/**
 * The launcher's side of Horizon's graphics settings.
 *
 * The client keeps them in `horizon-graphics.txt`, beside `options.txt` in the instance's game
 * folder, as `key:value` lines. The launcher writes the values the launcher owns (the Display
 * settings and the sidebar's resolution and FPS controls) before each launch, and the client
 * watches the file while it runs, so a later write applies to the running game as well. Every
 * other line the client saved stays.
 */
internal object HorizonGraphics {
    const val FILE = "horizon-graphics.txt"

    /** Horizon's sidebar settings (the Java engine keeps its own copy of this store). */
    const val OVERLAY_PREFS = "domrei_horizon_overlay_prefs"
    const val KEY_FPS_DISPLAY_ENABLED = "fps_display_enabled"
    const val KEY_FPS_OVERLAY_MODE = "fps_overlay_mode"
    const val KEY_GESTURE_ENABLED = "dynamic_gestures"

    fun overlayPreferences(context: Context) =
        context.getSharedPreferences(OVERLAY_PREFS, Context.MODE_PRIVATE)

    fun fpsDisplayEnabled(context: Context): Boolean =
        overlayPreferences(context).getBoolean(KEY_FPS_DISPLAY_ENABLED, false)

    /** Dynamic tap/hold gestures over the world (place/attack on tap, break/use on hold). */
    fun gestureEnabled(context: Context): Boolean =
        overlayPreferences(context).getBoolean(KEY_GESTURE_ENABLED, true)

    fun setGestureEnabled(context: Context, enabled: Boolean) {
        overlayPreferences(context).edit().putBoolean(KEY_GESTURE_ENABLED, enabled).apply()
    }

    /** The sidebar's Gesture switch changed; a running client reloads it within 250 ms. */
    fun setGestureEnabled(gameDir: File, enabled: Boolean) {
        update(gameDir, mapOf("gesture" to if (enabled) "true" else "false"))
    }

    /** `fps` or `graph`: the overlay Horizon last used while the switch was on. */
    fun fpsOverlayMode(context: Context): String {
        val mode = overlayPreferences(context).getString(KEY_FPS_OVERLAY_MODE, "fps")
        return if (mode == "graph") "graph" else "fps"
    }

    /**
     * The launcher's Display resolution scaler, mapped onto Horizon's render scale. Horizon
     * accepts 50..200%; the launcher slider is 25..200%, so anything below 50 becomes 50.
     */
    fun renderScale(context: Context): Int =
        DisplayPreferences(context, DisplayScope.HORIZON).loadResolutionScale()

    /** Writes the launcher's Display and sidebar choices before the client starts. */
    fun applyLauncherSettings(context: Context, gameDir: File) {
        val vsync = DisplayPreferences(context, DisplayScope.HORIZON).loadSurfaceVsync()
        update(
            gameDir,
            linkedMapOf(
                "resolutionScale" to renderScale(context).toString(),
                "overlay" to if (fpsDisplayEnabled(context)) fpsOverlayMode(context) else "off",
                "gesture" to if (gestureEnabled(context)) "true" else "false",
                // FIFO presents on the display's vsync; Auto lets Horizon pick Immediate or
                // Mailbox when vsync is off, which is what keeps the frame rate uncapped.
                "presentMode" to if (vsync) "fifo" else "auto",
            ),
        )
    }

    /** The sidebar's resolution slider committed; a running client reloads it within 250 ms. */
    fun setResolutionScale(gameDir: File, scale: Int) {
        update(gameDir, mapOf("resolutionScale" to scale.coerceIn(50, 200).toString()))
    }

    /** The sidebar's Performance overlay choice changed; a running client reloads it in 250 ms. */
    fun setOverlayMode(gameDir: File, mode: String) {
        val overlay = when (mode) {
            "graph" -> "graph"
            "fps" -> "fps"
            else -> "off"
        }
        update(gameDir, mapOf("overlay" to overlay))
    }

    /**
     * The client's own graphics screen may have changed the same values while the game ran (it
     * saves the file when a setting changes). Fold them back into the launcher's stores when the
     * activity ends, so the launcher settings and both sidebars show what Horizon will use.
     */
    fun syncToLauncher(context: Context, gameDir: File) {
        val values = read(gameDir)
        values["resolutionScale"]?.trim()?.toIntOrNull()?.let { scale ->
            DisplayPreferences(context, DisplayScope.HORIZON).saveResolutionScale(scale)
        }
        values["overlay"]?.trim()?.let { overlay ->
            overlayPreferences(context).edit()
                .putBoolean(KEY_FPS_DISPLAY_ENABLED, overlay == "fps" || overlay == "graph")
                .putString(
                    KEY_FPS_OVERLAY_MODE,
                    if (overlay == "graph") "graph" else "fps",
                )
                .apply()
        }
        values["gesture"]?.trim()?.let { gesture ->
            setGestureEnabled(context, gesture == "true")
        }
    }

    /** The `key:value` lines currently in the instance's graphics file. */
    private fun read(gameDir: File): Map<String, String> {
        val lines = runCatching { File(gameDir, FILE).readLines() }.getOrDefault(emptyList())
        return buildMap {
            for (line in lines) {
                val separator = line.indexOf(':')
                if (separator > 0) {
                    put(line.substring(0, separator).trim(), line.substring(separator + 1))
                }
            }
        }
    }

    /** Replaces or appends `key:value` lines, keeping every other client setting as it was. */
    private fun update(gameDir: File, values: Map<String, String>) {
        val file = File(gameDir, FILE)
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList()).toMutableList()
        val pending = values.toMutableMap()
        for (index in lines.indices) {
            val key = lines[index].substringBefore(':', "").trim()
            val value = pending.remove(key) ?: continue
            lines[index] = "$key:$value"
        }
        pending.forEach { (key, value) -> lines.add("$key:$value") }
        runCatching {
            file.parentFile?.mkdirs()
            val text = lines.joinToString("\n", postfix = "\n")
            // Rename over the old file: the running client's watcher must never read a partial
            // write (it also waits for a stable timestamp, but rename makes it a single step).
            val temporary = File(file.parentFile, "$FILE.tmp")
            temporary.writeText(text, Charsets.UTF_8)
            if (!temporary.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                temporary.delete()
            }
        }.onFailure { HorizonLog.note("could not write $FILE: ${it.message}") }
    }
}
