package com.domrei.gameengine.log

import android.content.Context
import java.io.File

/** Horizon's own session log: `latest.log` plus timestamped session files. */
class EngineLogManager(
    val logsDir: File
) {
    constructor(context: Context) : this(
        logsDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
    )

    val latestLogFile: File get() = File(logsDir, "latest.log")

    @Volatile
    var activeSessionLogFile: File? = null
        private set

    init {
        if (!logsDir.exists()) logsDir.mkdirs()
    }

    @Synchronized
    fun startNewSession(instanceName: String): File {
        logsDir.mkdirs()
        latestLogFile.writeText("")
        return latestLogFile
    }

    @Synchronized
    fun appendLogLines(lines: List<String>, writeToLatest: Boolean = true) {
        if (lines.isEmpty()) return
        if (writeToLatest) {
            runCatching { latestLogFile.appendText(lines.joinToString("\n", postfix = "\n")) }
        }
    }
}
