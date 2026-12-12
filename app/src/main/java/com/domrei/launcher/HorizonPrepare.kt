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

    /** Extracts the generated data bundled in the APK over the prepared folder. */
    suspend fun installGenerated(context: Context, resources: File): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                resources.mkdirs()
                context.assets.open("horizon-generated.zip").use { input ->
                    java.util.zip.ZipInputStream(input).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory && !entry.name.startsWith("assets/")) {
                                val target = File(resources, entry.name)
                                if (!target.canonicalPath.startsWith(
                                        resources.canonicalPath + File.separator,
                                    )
                                ) {
                                    error("unsafe resource entry: ${entry.name}")
                                }
                                target.parentFile?.mkdirs()
                                target.outputStream().use { zip.copyTo(it) }
                            }
                            entry = zip.nextEntry
                        }
                    }
                }
            }
        }

    /**
     * The preparer's shared inputs: the bundled root, the player's own Minecraft folder, the
     * pinned Mojang version JSON (the launcher rewrites its local one) and where the resources go.
     */
    private fun inputs(
        root: File,
        minecraftDir: File,
        pinnedManifest: File,
        resources: File,
    ): List<String> = buildList {
        add("--root"); add(root.absolutePath)
        add("--minecraft-dir"); add(minecraftDir.absolutePath)
        add("--version-json"); add(pinnedManifest.absolutePath)
        add("--output"); add(resources.absolutePath)
    }

    /**
     * Imports the client's assets/data and worldgen bundles; no Java is started. The server jar
     * the provisioner downloaded is the import's server side (`--server-jar` is only accepted by
     * this mode, not by the `sounds`/`languages`/... passes).
     */
    suspend fun assetsOnly(
        context: Context,
        root: File,
        minecraftDir: File,
        pinnedManifest: File,
        version: String,
        resources: File,
    ): Result<Unit> {
        val arguments = buildList {
            add("--assets-only")
            addAll(inputs(root, minecraftDir, pinnedManifest, resources))
            val serverJar = File(minecraftDir, "horizon-server-$version.jar")
            if (serverJar.isFile) {
                add("--server-jar"); add(serverJar.absolutePath)
            }
        }
        return runPreparer(context, arguments)
    }

    /** Runs one of the Java-free extra passes: sounds, languages, fonts, packs or panorama. */
    suspend fun addAssets(
        context: Context,
        kind: String,
        root: File,
        minecraftDir: File,
        pinnedManifest: File,
        resources: File,
    ): Result<Unit> = runPreparer(
        context,
        listOf(kind) + inputs(root, minecraftDir, pinnedManifest, resources),
    )

    private suspend fun runPreparer(context: Context, arguments: List<String>): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val process = ProcessBuilder(
                    listOf(executable(context).absolutePath) + arguments,
                ).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                val code = process.waitFor()
                if (code != 0) {
                    error(
                        output.lineSequence().map { it.trim() }
                            .firstOrNull { it.isNotEmpty() }
                            ?: "horizon-prepare exited with status $code",
                    )
                }
            }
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
