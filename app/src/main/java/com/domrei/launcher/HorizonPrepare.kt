package com.domrei.launcher

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/**
 * Runs Horizon's own preparer (`horizon-prepare`) before the game activity starts.
 *
 * Preparing with the Java exporters happens at build time (`.github/workflows/horizon-resources.yml`)
 * and the generated data ships in the APK as `assets/horizon-generated.zip` (that bundle leaves out
 * `assets/`, which is large). On the device the launcher downloads the pinned game files, extracts
 * the bundle, and has the native preparer copy the assets, sounds and the extras (`--assets-only`,
 * `sounds`, ...): all of it is Java-free, and the version pins come bundled in the APK rather than
 * from a preparer root. The preparer's own `--check` confirms the folder is complete before the
 * game starts.
 *
 * The APK ships the binary as `lib/arm64-v8a/libhorizon_prepare.so`. The app targets API 28, so it
 * may execute a binary from its own files: it is copied to `files/horizon/prepare/` once and made
 * executable. (`targetSdk` 29+ would refuse that exec.)
 */
internal object HorizonPrepare {
    private const val BUNDLED = "lib/arm64-v8a/libhorizon_prepare.so"
    private const val EXECUTABLE = "horizon-prepare"

    /**
     * The preparer's inputs for the Java-free passes: the pins (its root), the launcher's downloaded
     * game files, the pinned version JSON the launcher fetched and where the resources go.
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
     * Copies the client's assets/data and the worldgen bundles from the downloaded game files; no
     * Java is started. The generated data itself came from the APK bundle already. The server jar
     * the launcher downloaded is the import's server side (`--server-jar` is only accepted by this
     * mode, not by the `sounds`/`languages`/... passes).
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

    /**
     * Extracts the generated data bundled in the APK over the prepared folder. The bundle is the
     * exporters' output (assets and sounds included), so it needs neither the preparer's root nor
     * the game files beyond the pinned ones the launcher downloads.
     */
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
     * The preparer's `--check` inputs: the pins (its root) and where the resources go. The root holds
     * only the bundled `research-lock.json` now, which [HorizonLauncher.ensureRoot] writes.
     */
    private fun inputs(root: File, resources: File): List<String> = buildList {
        add("--root"); add(root.absolutePath)
        add("--output"); add(resources.absolutePath)
    }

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
                    listOf(executable(context).absolutePath, "--check") + inputs(root, resources),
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
