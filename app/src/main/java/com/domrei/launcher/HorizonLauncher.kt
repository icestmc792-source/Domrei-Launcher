package com.domrei.launcher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.system.Os
import com.domrei.gameengine.log.EngineLogManager
import android.view.WindowManager
import kotlin.math.roundToInt
import com.domrei.launcher.minecraft.MinecraftInstanceManager
import java.io.File
import java.nio.file.Files

/**
 * Starts a Horizon instance: Horizon's Rust client (`libmain.so`) is a `NativeActivity` that runs
 * in this app's process, so the environment set here is what its `android_main` reads.
 *
 * The client takes `--resources`, `--game-dir`, `--home` and `--session-file` on the command line
 * on desktop; Android starts it without arguments, so [com.domrei.launcher] passes them as the
 * `HORIZON_*` variables instead. Resource preparation is Java-free and runs before this: the
 * launcher downloads the game files [HorizonLauncher.pinnedVersion] names, overlays the generated
 * data bundled in the APK, and lets the native preparer copy the assets (see [HorizonPrepare]).
 * The version's pins come from [horizonPins], bundled in the app, so no preparer root is needed.
 * The game starts only after the native `horizon-prepare --check` accepts the prepared folder.
 */
internal object HorizonLauncher {
    /** Where Horizon's own files (logs, the extracted preparer and its root, the input ring) live. */
    fun home(context: Context): File = File(context.filesDir, "horizon")

    /**
     * The pinned Minecraft files the launcher downloads (versions/, libraries/, assets/ and the
     * server jar), in the app's private storage (`data/data`). The client reads them from there;
     * they are not player data.
     */
    fun gameFilesDir(context: Context): File = File(context.filesDir, "minecraft")

    /**
     * The prepared resources: the big folder the client reads (`HORIZON_RESOURCES`). It lives
     * under `Android/data` beside the instances, so the player can see and manage it.
     */
    fun resourcesDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "horizon/resources")
    }

    /**
     * The pinned Minecraft version, from the bundled `horizon-lock.json` (the launcher-side copy of
     * Horizon's `research-lock.json`). The preparer's root is no longer needed at runtime: it only
     * carried the Java exporters and the parity sources, none of which Android runs.
     */
    fun pinnedVersion(context: Context): String? = horizonPins(context)
        ?.optJSONObject("minecraft")
        ?.optString("version")
        ?.takeIf { it.isNotBlank() }

    private var bundledPins: org.json.JSONObject? = null

    /** The bundled version pins (`horizon-lock.json` in the APK's assets), parsed once. */
    @Synchronized
    fun horizonPins(context: Context): org.json.JSONObject? {
        bundledPins?.let { return it }
        return runCatching {
            context.assets.open("horizon-lock.json").use { input ->
                org.json.JSONObject(input.bufferedReader().readText())
            }
        }.onSuccess { bundledPins = it }
            .onFailure { HorizonLog.note("could not read the bundled Horizon pins: ${it.message}") }
            .getOrNull()
    }

    /**
     * The preparer's root: `--root`/`--check` read `research-lock.json` from it, so the bundled pins
     * are also written there (a few kilobytes). The folder is a scratch directory in the app's
     * private files, beside the extracted preparer.
     */
    internal fun ensureRoot(context: Context): File {
        val root = File(home(context), "root")
        val pins = horizonPins(context) ?: return root
        // Always current: a build that ships newer pins must not keep an older root's version.
        val lock = File(root, "research-lock.json")
        runCatching {
            if (lock.isFile && lock.readText(Charsets.UTF_8) == pins.toString()) return root
            root.mkdirs()
            lock.writeText(pins.toString(), Charsets.UTF_8)
        }.onFailure { HorizonLog.note("could not write the preparer pins: ${it.message}") }
        return root
    }

    fun launch(
        context: Context,
        instance: LauncherInstance,
        instanceManager: MinecraftInstanceManager,
        account: LauncherAccount? = null,
    ) {
        // The client links AAudio, which exists only from Android 8.0 (API 26).
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
            android.widget.Toast.makeText(
                context,
                R.string.horizon_requires_android_8,
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        val home = home(context)
        val resources = resourcesDir(context)
        val root = File(home, "root")
        val logs = File(home, "logs")
        val gameDir = instanceManager.gameDirFor(instance.id)
        listOf(home, resources, logs, gameDir).forEach { it.mkdirs() }
        val crashReports = File(gameDir, "crash-reports").apply { mkdirs() }
        linkCrashReports(home, crashReports)

        // The launcher's Display settings are Horizon's too: its resolution scale and VSync in
        // the client's own files, so the next start uses what the launcher shows. The client also
        // reads options.txt: keep its Max FPS uncapped and enableVsync in step with the launcher.
        runCatching {
            applyOptimalOptions(
                gameDir,
                DisplayPreferences(context, DisplayScope.HORIZON).loadSurfaceVsync(),
            )
        }.onFailure { HorizonLog.note("could not write Horizon options: ${it.message}") }
        HorizonGraphics.applyLauncherSettings(context, gameDir)

        // Horizon logs in its private home: `latest.log` for the native client's output.
        val logFile = HorizonLog.start(
            logManager = EngineLogManager(context.applicationContext),
            instanceName = instance.name,
            details = listOf(
                "[Horizon] Minecraft ${instance.mcVersion}",
                "[Horizon] Root: ${root.absolutePath}",
                "[Horizon] Resources: ${resources.absolutePath}",
                "[Horizon] Game directory: ${gameDir.absolutePath}",
                "[Horizon] Game log: ${File(home, "logs/latest.log").absolutePath}",
                "[Horizon] Crash reports: ${crashReports.absolutePath}",
            ),
        )

        // Extract the bundled preparer root on the first launch; it can take a moment, and the
        // log session above already exists for it.
        ensureRoot(context)

        // The client's launch options (`--resources`, `--game-dir`, `--home`) and the rest of its
        // environment. HorizonActivity runs in its own process, which does not inherit the
        // launcher's setenv calls, so the values travel as extras and are applied there before
        // super.onCreate starts the native glue thread.
        val env = Bundle().apply {
            putString("HORIZON_RESOURCES", resources.absolutePath)
            putString("HORIZON_GAME_DIR", gameDir.absolutePath)
            // `--home` holds the client's own `logs/` and `crash-reports/`; the launcher's log
            // (`HORIZON_LOG_FILE`) is separate and lives with the Java engine's.
            putString("HORIZON_HOME", home.absolutePath)
            putString("HORIZON_LOG_FILE", logFile.absolutePath)
            // horizon-prepare's inputs: the bundled root and the player's own Minecraft, which the
            // launcher lays out like the official launcher (versions/, libraries/, assets/).
            putString("LD_LIBRARY_PATH", context.applicationInfo.nativeLibraryDir)
            // One exporter JVM at a time: the first preparation runs the data generator and several
            // exporters, and three JVMs at once can push the app's process out of memory on a
            // phone. The loading screen makes the longer wait visible.
            putString("HORIZON_PREPARE_JOBS", "1")
            // The touch HUD writes into this ring; the client reads it and feeds the events to
            // the running game. See HorizonInputRing and horizon-android's input reader.
            val inputRing = File(home, "tmp/input.mmap")
            // The file outlives a launch, and the reader starts at index 0: a leftover ring would
            // replay the last session's whole history (look drags included) into the new game, as
            // a burst at world load that freezes it. Start each launch from an empty ring.
            runCatching { inputRing.delete() }
            putString("HORIZON_INPUT_FILE", inputRing.absolutePath)
            // winit has no monitor refresh rate on Android, so the F3 line printed "@0Hz". The
            // display's real rate gives it the number the rest of the game already uses.
            putString("HORIZON_REFRESH_MILLIHZ", displayRefreshMillihertz(context).toString())
            // The selected account is the player: the same name the Java engine launches with
            // (an offline UUID is derived from it), its saved skin and cape, and the model.
            account?.username?.takeIf { it.isNotBlank() }?.let {
                putString("HORIZON_PLAYER_NAME", it)
            }
            // A Microsoft account also needs its session: online-mode servers make the client
            // call the session service with the account's access token before they admit it.
            // The file is read once at start and deleted by the client; write a fresh one every
            // launch (an old token or a stale file would be refused).
            val sessionFile = File(home, "tmp/session.json")
            runCatching { sessionFile.delete() }
            if (account != null && AccountSkinManager.isMicrosoftAccount(account)) {
                writeSessionFile(sessionFile, account)?.let {
                    putString("HORIZON_SESSION_FILE", it)
                }
            }
            account?.let { selected ->
                AccountSkinManager.existingSkinFile(context, selected)?.let {
                    putString("HORIZON_OFFLINE_SKIN", it.absolutePath)
                }
                putString(
                    "HORIZON_OFFLINE_SKIN_MODEL",
                    if (selected.skinVariant == com.domrei.skinview.SkinModel.SLIM) "slim" else "classic",
                )
                AccountSkinManager.existingCapeFile(context, selected)?.let {
                    putString("HORIZON_OFFLINE_CAPE", it.absolutePath)
                }
            }
            // NativeActivity's glue thread is spawned from RUST_MIN_STACK; without this it gets
            // Rust's default 2 MiB, too small for the guest (and JNI's stack check then fails on
            // audio). HorizonActivity sets it too, before loading the library.
            putString("RUST_MIN_STACK", (160L * 1024 * 1024).toString())
        }

        val intent = Intent().apply {
            setClassName(context.packageName, HorizonActivity::class.java.name)
            putExtra(HorizonActivity.EXTRA_ENV, env)
            putExtra(HorizonActivity.EXTRA_LOG_FILE, logFile.absolutePath)
        }
        context.startActivityNoTransition(
            intent = intent,
            extraFlags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION,
        )
    }

    /**
     * Horizon writes crash reports under its private home (`crash-reports/`). The player needs
     * them beside the instance, in `Android/data`, so the instance's folder gets the real
     * directory and the old home path becomes a symlink to it. Reports from before this change
     * are moved into the instance on the first launch that uses it.
     */
    private fun linkCrashReports(home: File, target: File) {
        val link = File(home, "crash-reports")
        val linkPath = link.toPath()
        runCatching {
            if (Files.isSymbolicLink(linkPath)) {
                // A previous instance's link: remove the link, not what it points at.
                Files.deleteIfExists(linkPath)
            } else if (link.isDirectory) {
                link.listFiles()?.forEach { report ->
                    val destination = File(target, report.name)
                    if (!report.renameTo(destination)) {
                        runCatching { report.copyTo(destination, overwrite = false) }
                        report.delete()
                    }
                }
                link.deleteRecursively()
            } else if (link.exists()) {
                link.delete()
            }
            Os.symlink(target.absolutePath, link.absolutePath)
        }.onFailure {
            HorizonLog.note(
                "could not put crash reports in ${target.absolutePath}: ${it.message}",
            )
        }
    }

    /** Fills in missing options.txt values the way the old Java optimizer did. */
    private fun applyOptimalOptions(gameDir: File, vsync: Boolean) {
        if (!gameDir.exists()) gameDir.mkdirs()
        val optionsFile = File(gameDir, "options.txt")
        val existingLines = if (optionsFile.isFile) {
            runCatching { optionsFile.readLines() }.getOrElse { emptyList() }
        } else { emptyList() }
        val orderedMap = linkedMapOf<String, String>()
        val passthroughComments = mutableListOf<String>()
        for (line in existingLines) {
            val sep = line.indexOf(':')
            if (sep > 0) orderedMap[line.substring(0, sep)] = line.substring(sep + 1)
            else if (line.isNotBlank()) passthroughComments += line
        }
        val defaults = mapOf(
            "maxFps" to "260",
            "entityShadows" to "false",
            "particles" to "1",
            "mipmapLevels" to "2",
            "renderClouds" to "\"fast\"",
            "renderDistance" to "8",
            "simulationDistance" to "6",
            "biomeBlendRadius" to "1",
            "entityDistanceScaling" to "0.75",
        )
        var changed = !optionsFile.isFile
        for ((key, value) in defaults) if (!orderedMap.containsKey(key)) { orderedMap[key] = value; changed = true }
        val desired = vsync.toString()
        if (orderedMap["enableVsync"] != desired) { orderedMap["enableVsync"] = desired; changed = true }
        if (!changed) return
        val lines = buildList { addAll(passthroughComments); orderedMap.forEach { (k, v) -> add("$k:$v") } }
        runCatching { optionsFile.writeText(lines.joinToString("\n", postfix = "\n")) }
    }

    /**
     * Writes the launcher's Microsoft session in the JSON the client reads
     * (`--session-file`: name, uuid, access token, `user_type` "msa"). The file must be fresh
     * and readable by its owner only; the client refuses anything looser or older than two
     * minutes, then deletes it. Returns the path, or null when the account has no usable token.
     */
    private fun writeSessionFile(file: File, account: LauncherAccount): String? {
        val token = account.accessToken?.takeIf { it.isNotBlank() } ?: return null
        val uuid = account.uuid?.takeIf { it.isNotBlank() } ?: return null
        val name = account.username.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(
                org.json.JSONObject()
                    .put("name", name)
                    .put("uuid", uuid)
                    .put("access_token", token)
                    .put("user_type", "msa")
                    .toString(),
                Charsets.UTF_8,
            )
            // 0600: the client refuses a file other users can read.
            Os.chmod(file.absolutePath, 384)
            file.absolutePath
        }.getOrElse {
            HorizonLog.note("could not write the account session: ${it.message}")
            runCatching { file.delete() }
            null
        }
    }

    /** The display's refresh rate in millihertz, which winit cannot report on Android. */
    private fun displayRefreshMillihertz(context: Context): Int {
        val hz = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display?.refreshRate
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(WindowManager::class.java)?.defaultDisplay?.refreshRate
            }
        }.getOrNull()?.takeIf { it > 0f } ?: 60f
        return (hz * 1000f).roundToInt()
    }
}
