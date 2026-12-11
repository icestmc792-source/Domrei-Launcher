package com.domrei.launcher

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * Runs Horizon's own preparer (`horizon-prepare`) before the game activity starts.
 *
 * The native client can prepare its resources itself, but that happens inside `HorizonActivity`,
 * behind its loading dialog: the launcher's progress screen is already gone by then. Running the
 * same Rust preparer here means every preparation step — importing the pinned game files,
 * compiling the Java exporters, running them, copying sounds — advances the launcher's progress
 * bar, and the activity starts only when the resources are ready.
 *
 * The APK ships the binary as `lib/arm64-v8a/libhorizon_prepare.so`. The app targets API 28, so it
 * may execute a binary from its own files: it is copied to `files/horizon/prepare/` once and made
 * executable. (`targetSdk` 29+ would refuse that exec.)
 */
internal object HorizonPrepare {
    private const val BUNDLED = "libhorizon_prepare.so"
    private const val EXECUTABLE = "horizon-prepare"

    /**
     * The executable to run, extracted from the APK once.
     *
     * The preparer is packaged as `lib/arm64-v8a/libhorizon_prepare.so` (a jniLibs entry, so the
     * installer keeps it) but it is not a library: read its bytes and write them somewhere they
     * can be executed (allowed because the app targets API 28). This also works whether the APK
     * stores jniLibs compressed with install-time extraction or uncompressed.
     */
    private fun executable(context: Context): File {
        val directory = File(context.filesDir, "horizon/prepare").apply { mkdirs() }
        val target = File(directory, EXECUTABLE)
        val entryName = "lib/arm64-v8a/$BUNDLED"
        ZipFile(context.applicationInfo.sourceDir).use { zip ->
            val entry = zip.getEntry(entryName)
                ?: error("missing $entryName in the APK")
            if (!target.isFile || target.length() != entry.size) {
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                target.setExecutable(true, false)
            }
        }
        return target
    }

    /**
     * Prepares `resources` from the pinned files in `minecraftDir`.
     *
     * `onMessage` receives the preparer's human lines and `onFraction` its JSON `{"fraction": …}`
     * values (0..1), so the caller can drive a progress bar. A `{"error": …}` line becomes the
     * failure message.
     */
    suspend fun run(
        context: Context,
        root: File,
        minecraftDir: File,
        pinnedManifest: File,
        javaHome: String,
        version: String,
        resources: File,
        onMessage: (String) -> Unit,
        onFraction: (Float) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val executable = executable(context)
            val environment = mapOf(
                "HORIZON_PREPARE_JOBS" to "1",
                "JAVA_HOME" to javaHome,
                "LD_LIBRARY_PATH" to listOf(
                    File(javaHome, "lib").absolutePath,
                    context.applicationInfo.nativeLibraryDir,
                ).joinToString(":"),
            )
            // Sounds are a separate, optional pass: a network failure must not stop the game
            // from starting, and an existing copy is skipped.
            val sounds = File(resources, "assets/minecraft/sounds.json")
            val needSounds = !sounds.isFile
            val prepareSpan = if (needSounds) 0.85f else 1f

            val prepare = buildList {
                add(executable.absolutePath)
                add("--prepare")
                add("--root")
                add(root.absolutePath)
                add("--minecraft-dir")
                add(minecraftDir.absolutePath)
                // The launcher's own version JSON is rewritten (local paths); the preparer accepts
                // the pinned Mojang file, which `ensurePinnedManifest` put on disk.
                add("--version-json")
                add(pinnedManifest.absolutePath)
                add("--java-home")
                add(javaHome)
                add("--output")
                add(resources.absolutePath)
                val serverJar = File(minecraftDir, "horizon-server-$version.jar")
                if (serverJar.isFile) {
                    add("--server-jar")
                    add(serverJar.absolutePath)
                }
                add("--progress")
                add("json")
            }
            runCommand(prepare, environment, onMessage, onFraction, 0f, prepareSpan).getOrThrow()

            if (needSounds) {
                val soundCommand = buildList {
                    add(executable.absolutePath)
                    add("sounds")
                    add("--root")
                    add(root.absolutePath)
                    add("--minecraft-dir")
                    add(minecraftDir.absolutePath)
                    add("--version-json")
                    add(pinnedManifest.absolutePath)
                    add("--output")
                    add(resources.absolutePath)
                    add("--progress")
                    add("json")
                }
                runCommand(
                    soundCommand,
                    environment,
                    onMessage,
                    onFraction,
                    prepareSpan,
                    1f - prepareSpan,
                ).onFailure { onMessage("sounds could not be copied: ${it.message}") }
            }
            onFraction(1f)
        }
    }

    /** One preparer process; its JSON fraction is mapped into [base]..[base] + [span]. */
    private fun runCommand(
        command: List<String>,
        environment: Map<String, String>,
        onMessage: (String) -> Unit,
        onFraction: (Float) -> Unit,
        base: Float,
        span: Float,
    ): Result<Unit> = runCatching {
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .apply { environment().putAll(environment) }
            .start()
        process.outputStream.close()
        var lastError: String? = null
        process.inputStream.bufferedReader().use { reader ->
            reader.forEachLine { line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("{")) {
                    if (trimmed.isNotEmpty()) onMessage(trimmed)
                    return@forEachLine
                }
                val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return@forEachLine
                when {
                    json.has("fraction") -> {
                        val fraction = json.optDouble("fraction", 0.0).toFloat()
                        onFraction((base + span * fraction).coerceIn(0f, 1f))
                    }
                    json.has("message") -> onMessage(json.optString("message"))
                    json.has("error") -> lastError = json.optString("error")
                }
            }
        }
        val code = process.waitFor()
        if (code != 0 || lastError != null) {
            throw IllegalStateException(
                lastError ?: "horizon-prepare exited with status $code",
            )
        }
    }
}
