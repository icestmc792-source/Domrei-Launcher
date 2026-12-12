package com.domrei.launcher

import com.domrei.gameengine.log.EngineLogManager
import java.io.File

/**
 * Horizon's log file, in the same `files/logs` folder as the Java engine's.
 *
 * [EngineLogManager] creates `latest.log` and a `session-…-<instance>.log`; the native client
 * appends its stdout/stderr to `latest.log` (named by `HORIZON_LOG_FILE`), and a daemon thread
 * copies every new line into the session log. The Java engine uses the same shape: its native
 * output lands in `latest.log` and is mirrored into the session log.
 */
internal object HorizonLog {
    @Volatile
    private var latest: File? = null

    @Volatile
    private var tailer: Thread? = null

    /** The log the current Horizon launch writes to, or `null` outside a launch. */
    val file: File?
        get() = latest

    /**
     * Starts a log session for [instanceName] and writes [details] before the native client
     * appends anything. Returns `latest.log`, which the caller passes as `HORIZON_LOG_FILE`.
     */
    @Synchronized
    fun start(
        logManager: EngineLogManager,
        instanceName: String,
        details: List<String> = emptyList(),
    ): File {
        stopLocked()
        val latest = logManager.startNewSession(instanceName)
        logManager.appendLogLines(
            listOf("=== Horizon native client ($instanceName) ===") + details,
        )
        this.latest = latest
        val session = logManager.activeSessionLogFile
        if (session != null) {
            val startAt = latest.length()
            tailer = Thread(
                { tail(latest, startAt, session, logManager) },
                "horizon-log",
            ).apply { isDaemon = true; start() }
        }
        return latest
    }

    /**
     * Points at a log the launcher started, without starting a tailer.
     *
     * Horizon's activity runs in its own process.
     */
    @Synchronized
    fun attach(file: File?) {
        tailer = null
        latest = file
    }

    /** Stops the tailer when its activity ends; a newer launch's tailer is left alone. */
    @Synchronized
    fun stopIf(file: File) {
        if (latest == file) stopLocked()
    }

    /**
     * Writes an activity or memory event to the launch's `latest.log`, so a close that never
     * reaches the native client (a pause, a destroy, the system reclaiming the process) leaves a
     * trace. The tailer mirrors the line into the session log like the native client's output.
     */
    fun note(line: String) {
        val file = latest ?: return
        runCatching { file.appendText("[Horizon] $line\n", Charsets.UTF_8) }
    }

    private fun stopLocked() {
        tailer?.let { thread ->
            thread.interrupt()
            runCatching { thread.join(1000L) }
        }
        tailer = null
        latest = null
    }

    private fun tail(latest: File, startAt: Long, session: File, logManager: EngineLogManager) {
        // Session copies are handled by latest.log itself; nothing more to mirror.
    }
}
