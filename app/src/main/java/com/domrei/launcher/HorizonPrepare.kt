package com.domrei.launcher

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/**
 * Horizon's resources are prepared by `horizon-prepare` from the player's own Minecraft copy.
 * Preparing them runs Java exporters, so this launcher does not prepare: it accepts an already
 * prepared `resources` folder (for example, one made by an earlier version) and runs the
 * preparer's `--check`, which uses no Java, to confirm it is complete before starting the game.
 */
internal object HorizonPrepare {
    private const val BUNDLED = "lib/arm64-v8a/libhorizon_prepare.so"
    private const val EXECUTABLE = "horizon-prepare"

    /** The preparer executable, extracted from the APK once. */
    private fun executable(context: Context): File {
        val directory = File(context.filesDir, "horizon/prepare").apply { mkdirs() }
        val target = File(directory, EXECUTABLE)
        ZipFile(context.applicationInfo.sourceDir).use { zip ->
            val entry = zip.getEntry(BUNDLED) ?: error("missing $BUNDLED in the APK")
            if (!target.isFile || target.length() != entry.size) {
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                target.setExecutable(true, false)
            }
        }
        return target
    }

    /** Verifies `resources` with `horizon-prepare --check`; no Java is started. */
    suspend fun check(context: Context, root: File, resources: File): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val process = ProcessBuilder(
                    executable(context).absolutePath,
                    "--check",
                    "--root",
                    root.absolutePath,
                    "--output",
                    resources.absolutePath,
                ).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                val code = process.waitFor()
                if (code != 0) {
                    error(
                        output.lineSequence()
                            .map { it.trim() }
                            .firstOrNull { it.isNotEmpty() }
                            ?: "Horizon resources are not prepared (horizon-prepare --check exited $code)",
                    )
                }
            }
        }
}
