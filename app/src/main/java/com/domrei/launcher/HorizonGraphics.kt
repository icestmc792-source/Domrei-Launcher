package com.domrei.launcher

import android.content.Context
import java.io.File

/**
 * The launcher's side of Horizon's graphics settings.
 *
 * The client keeps them in `horizon-graphics.txt`, beside `options.txt` in the instance's game
 * folder, as `key:value` lines, and reads that file once when it starts. The launcher writes the
 * values the launcher owns (the Display settings and the sidebar's resolution and FPS controls)
 * before each launch, so the next start uses them. Every other line the client saved stays.
 */
internal object HorizonGraphics {
    const val FILE = "horizon-graphics.txt"

    /** Horizon's sidebar settings (the Java engine keeps its own copy of this store). */
    const val OVERLAY_PREFS = "domrei_horizon_overlay_prefs"
    const val KEY_FPS_DISPLAY_ENABLED = "fps_display_enabled"

    fun overlayPreferences(context: Context) =
        context.getSharedPreferences(OVERLAY_PREFS, Context.MODE_PRIVATE)

    fun fpsDisplayEnabled(context: Context): Boolean =
        overlayPreferences(context).getBoolean(KEY_FPS_DISPLAY_ENABLED, false)

    /**
     * The launcher's Display resolution scaler, mapped onto Horizon's render scale. Horizon
     * accepts 50..200%; the launcher slider is 25..100%, so anything below 50 becomes 50.
     */
    fun renderScale(context: Context): Int =
        DisplayPreferences(context).loadResolutionScale().coerceIn(50, 200)

    /** Writes the launcher's Display and sidebar choices before the client starts. */
    fun applyLauncherSettings(context: Context, gameDir: File) {
        val vsync = DisplayPreferences(context).loadSurfaceVsync()
        update(
            gameDir,
            linkedMapOf(
                "resolutionScale" to renderScale(context).toString(),
                "overlay" to if (fpsDisplayEnabled(context)) "fps" else "off",
                // FIFO presents on the display's vsync; Auto lets Horizon pick Immediate or
                // Mailbox when vsync is off, which is what keeps the frame rate uncapped.
                "presentMode" to if (vsync) "fifo" else "auto",
            ),
        )
    }

    /** The sidebar's resolution slider committed; the client reads it at the next start. */
    fun setResolutionScale(gameDir: File, scale: Int) {
        update(gameDir, mapOf("resolutionScale" to scale.coerceIn(50, 200).toString()))
    }

    /** The sidebar's FPS Display switch changed; the client reads it at the next start. */
    fun setFpsDisplay(gameDir: File, enabled: Boolean) {
        update(gameDir, mapOf("overlay" to if (enabled) "fps" else "off"))
    }

    /**
     * The client's own graphics screen may have changed the same values while the game ran (it
     * saves the file when a setting changes). Fold them back into the launcher's stores when the
     * activity ends, so the launcher settings and both sidebars show what Horizon will use.
     */
    fun syncToLauncher(context: Context, gameDir: File) {
        val values = read(gameDir)
        values["resolutionScale"]?.trim()?.toIntOrNull()?.let { scale ->
            DisplayPreferences(context).saveResolutionScale(scale.coerceIn(25, 100))
        }
        values["overlay"]?.trim()?.let { overlay ->
            overlayPreferences(context).edit()
                .putBoolean(KEY_FPS_DISPLAY_ENABLED, overlay == "fps" || overlay == "graph")
                .apply()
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
            file.writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        }.onFailure { HorizonLog.note("could not write $FILE: ${it.message}") }
    }
}
