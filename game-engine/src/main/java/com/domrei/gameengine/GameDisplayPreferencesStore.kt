package com.domrei.gameengine

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Atomic cross-process store for display settings shared between the launcher UI (`:app`) and
 * [GameActivity] (`:jvm`).
 *
 * Uses a single-file atomic temp+rename JSON document in `filesDir` because `SharedPreferences`
 * changes in one process are not synchronized cleanly into another live process.
 */
class GameDisplayPreferencesStore(private val rootDir: File) {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, DIR_NAME))

    private val settingsFile: File
        get() = File(rootDir, SETTINGS_FILE_NAME)

    /**
     * Loads the persisted resolution scale percentage (`25..200`), or `null` if not yet written.
     */
    @Synchronized
    fun loadResolutionScale(): Int? {
        if (!settingsFile.isFile) return null
        return runCatching {
            val json = JSONObject(settingsFile.readText(Charsets.UTF_8))
            if (!json.has(KEY_RESOLUTION_SCALE)) return@runCatching null
            GameSidebarMath.clampResolutionScale(json.getInt(KEY_RESOLUTION_SCALE))
        }.getOrNull()
    }

    /**
     * Atomically writes the resolution scale percentage (`25..200`) for both `:app` and `:jvm`.
     */
    @Synchronized
    fun saveResolutionScale(scale: Int): Int {
        val clamped = GameSidebarMath.clampResolutionScale(scale)
        rootDir.mkdirs()
        val existing = runCatching {
            if (settingsFile.isFile) JSONObject(settingsFile.readText(Charsets.UTF_8)) else JSONObject()
        }.getOrElse { JSONObject() }
        existing.put(KEY_RESOLUTION_SCALE, clamped)

        val tmpFile = File(rootDir, "$SETTINGS_FILE_NAME.tmp")
        tmpFile.writeText(existing.toString(), Charsets.UTF_8)
        if (settingsFile.exists() && !settingsFile.delete()) {
            // Fall back to direct overwrite if atomic replace cannot unlink prior file.
            settingsFile.writeText(existing.toString(), Charsets.UTF_8)
            tmpFile.delete()
            return clamped
        }
        if (!tmpFile.renameTo(settingsFile)) {
            settingsFile.writeText(existing.toString(), Charsets.UTF_8)
            tmpFile.delete()
        }
        return clamped
    }

    companion object {
        private const val DIR_NAME = "display_settings"
        private const val SETTINGS_FILE_NAME = "display_preferences.json"
        private const val KEY_RESOLUTION_SCALE = "resolutionScale"
    }
}
