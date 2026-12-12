package com.domrei.gameengine

import android.content.Context
import android.content.Intent
import android.os.Build
import com.domrei.gameengine.log.EngineLogManager
import com.domrei.gameengine.renderer.PreparedRenderer
import com.domrei.gameengine.renderer.RendererDescriptor
import com.domrei.gameengine.renderer.RendererManager
import com.domrei.gameengine.renderer.RendererType
import com.domrei.gameengine.renderer.VulkanDriverManager
import com.domrei.gameengine.runtime.DomreiJliRunner
import com.domrei.gameengine.runtime.DomreiJvmService
import com.domrei.gameengine.runtime.InstalledJavaRuntime
import com.domrei.gameengine.runtime.JavaRuntimeVersion
import com.domrei.gameengine.runtime.JdkManager
import com.domrei.gameengine.runtime.RuntimeAbi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class GameEngineState {
    IDLE,
    PREPARING_RUNTIME,
    PREPARING_RENDERER,
    BUILDING_SPEC,
    RUNNING,
    EXITED,
    FAILED
}

data class GameEngineStatus(
    val state: GameEngineState = GameEngineState.IDLE,
    val stageMessage: String = "Idle",
    val progress: Float = 0f,
    val activeInstanceName: String? = null,
    val activeRuntime: JavaRuntimeVersion? = null,
    val activeRenderer: RendererType? = null,
    val activeRendererDisplayName: String? = null,
    val exitCode: Int? = null,
    val errorMessage: String? = null
)

/**
 * Domrei-Launcher's clean-room Minecraft: Java Edition Game Engine for Android.
 *
 * Responsibilities:
 * 1. Auto-selects and downloads OpenJDK (JRE 8 / 17 / 21 / 25) from ZalithLauncher2.
 * 2. Prepares and configures the selected MojoLauncher renderer (GL4ES, LTW, Zink, Freedreno, Mesa, or plugin).
 * 3. Resolves Mojang + Fabric version JSONs, deduplicating Maven libraries and constructing
 *    the complete JVM & game command line.
 * 4. Launches and monitors the game process with real-time log streaming.
 */
class DomreiGameEngine(
    val jdkManager: JdkManager,
    val rendererManager: RendererManager,
    val logManager: EngineLogManager = EngineLogManager(File(jdkManager.runtimesDir.parentFile ?: jdkManager.runtimesDir, "logs")),
    private val appContext: Context? = null,
    val vulkanDriverManager: VulkanDriverManager = VulkanDriverManager(
        File(jdkManager.runtimesDir.parentFile ?: jdkManager.runtimesDir, "vulkan_drivers"),
    ),
) {
    constructor(context: Context) : this(
        jdkManager = JdkManager(context),
        rendererManager = RendererManager(context),
        logManager = EngineLogManager(context),
        appContext = context.applicationContext,
        vulkanDriverManager = VulkanDriverManager(context),
    )

    private val _status = MutableStateFlow(GameEngineStatus())
    val status: StateFlow<GameEngineStatus> = _status.asStateFlow()

    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    @Volatile
    private var activeProcess: Process? = null
    private var monitorJob: Job? = null

    /**
     * Ensures the required OpenJDK runtime and selected renderer are installed,
     * then builds a validated [MinecraftLaunchSpec].
     */
    suspend fun prepareAndBuildLaunchSpec(
        request: GameLaunchRequest,
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi(),
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): Result<MinecraftLaunchSpec> = withContext(Dispatchers.IO) {
        runCatching {
            appendLog("[DomreiEngine] Preparing launch for '${request.instanceName}' (MC ${request.minecraftVersion}, ${request.loaderType})")

            val baseVersionJsonFile = File(
                request.minecraftRootDir,
                "versions/${request.minecraftVersion}/${request.minecraftVersion}.json"
            )
            if (!baseVersionJsonFile.isFile) {
                throw IOException("Minecraft version JSON not found: ${baseVersionJsonFile.absolutePath}")
            }
            val baseJson = JSONObject(baseVersionJsonFile.readText())

            val fabricJson: JSONObject? = if (
                request.loaderType.equals("Fabric", ignoreCase = true) &&
                !request.loaderVersion.isNullOrBlank()
            ) {
                val fabricId = "fabric-loader-${request.loaderVersion}-${request.minecraftVersion}"
                val fabricFile = File(request.minecraftRootDir, "versions/$fabricId/$fabricId.json")
                if (fabricFile.isFile) JSONObject(fabricFile.readText()) else null
            } else {
                null
            }

            val jsonJavaMajor = baseJson.optJSONObject("javaVersion")?.optInt("majorVersion", 0)
                ?.takeIf { it > 0 }
            val targetRuntimeVersion = request.preferredRuntime
                ?: JdkManager.selectRuntimeForMinecraft(request.minecraftVersion, jsonJavaMajor)
            val targetRendererDescriptor = when {
                !request.preferredRendererDescriptorId.isNullOrBlank() -> {
                    val all = rendererManager.getAvailableRenderers()
                    all.firstOrNull { it.id.equals(request.preferredRendererDescriptorId, ignoreCase = true) }
                        ?: rendererManager.getSelectedRendererDescriptor()
                }
                request.preferredRenderer != null && request.preferredRenderer != RendererType.CUSTOM_PLUGIN -> {
                    RendererDescriptor.fromBuiltIn(request.preferredRenderer)
                }
                else -> rendererManager.getSelectedRendererDescriptor()
            }
            val targetRendererType = targetRendererDescriptor.effectiveType

            _status.value = GameEngineStatus(
                state = GameEngineState.PREPARING_RUNTIME,
                stageMessage = "Preparing ${targetRuntimeVersion.displayName}...",
                progress = 0.05f,
                activeInstanceName = request.instanceName,
                activeRuntime = targetRuntimeVersion,
                activeRenderer = targetRendererType,
                activeRendererDisplayName = targetRendererDescriptor.displayName
            )
            onProgress("Preparing ${targetRuntimeVersion.displayName}...", 0.05f)

            val installedRuntime = jdkManager.ensureRuntimeInstalled(
                version = targetRuntimeVersion,
                abi = abi
            ) { rtProgress ->
                val overall = 0.05f + rtProgress.progressFraction * 0.55f
                _status.value = _status.value.copy(
                    stageMessage = rtProgress.stage,
                    progress = overall
                )
                onProgress(rtProgress.stage, overall)
            }.getOrThrow()

            appendLog("[DomreiEngine] Runtime ready: ${installedRuntime.version.displayName} at ${installedRuntime.execHomeDir.absolutePath}")

            _status.value = _status.value.copy(
                state = GameEngineState.PREPARING_RENDERER,
                stageMessage = "Preparing ${targetRendererDescriptor.displayName} renderer...",
                progress = 0.62f
            )

            val useLwjgl34 = requiresLwjgl34(baseJson, fabricJson)

            val preparedRenderer = rendererManager.prepareRenderer(
                descriptor = targetRendererDescriptor,
                abi = abi,
                useAngle = request.useAngle,
                forceVsync = request.surfaceVsync,
                useLwjgl34 = useLwjgl34
            ) { stage, fraction ->
                val overall = 0.62f + fraction * 0.25f
                _status.value = _status.value.copy(
                    stageMessage = stage,
                    progress = overall
                )
                onProgress(stage, overall)
            }.getOrThrow()

            appendLog("[DomreiEngine] Renderer ready: ${preparedRenderer.customDisplayName ?: preparedRenderer.type.displayName} (${preparedRenderer.nativeLibFile.name})")

            _status.value = _status.value.copy(
                state = GameEngineState.BUILDING_SPEC,
                stageMessage = "Building launch command & classpath...",
                progress = 0.90f
            )
            onProgress("Building launch command & classpath...", 0.90f)

            val selectedCustomVulkan = if (!request.useSystemVulkanDriver && request.vulkanDriverLibPath.isNullOrBlank()) {
                vulkanDriverManager.getSelectedDriver()
            } else {
                null
            }
            val effectiveRequest = if (selectedCustomVulkan != null) {
                request.copy(
                    vulkanDriverLibPath = selectedCustomVulkan.primaryLibFile.absolutePath,
                    vulkanIcdPath = selectedCustomVulkan.icdFile.absolutePath,
                )
            } else {
                request
            }

            val spec = buildLaunchSpecFromJson(
                request = effectiveRequest,
                baseJson = baseJson,
                fabricJson = fabricJson,
                runtime = installedRuntime,
                renderer = preparedRenderer,
                useLwjgl34Override = useLwjgl34
            )

            appendLog("[DomreiEngine] Resolved ${spec.classpathEntries.size} classpath jars, mainClass=${spec.mainClass}")
            appendLog("[DomreiEngine] Frame pacing: vsync=${spec.surfaceVsync}, maxFps=${spec.targetFps}, bigCoreAffinity=opt-in")
            onProgress("Ready to launch ${request.instanceName}", 1.0f)
            spec
        }.onFailure { error ->
            if (error is CancellationException) throw error
            appendLog("[DomreiEngine] Preparation failed: ${error.message}")
            _status.value = _status.value.copy(
                state = GameEngineState.FAILED,
                stageMessage = error.message ?: "Failed to prepare game engine",
                errorMessage = error.message
            )
        }
    }

    /**
     * Constructs the [MinecraftLaunchSpec] directly from parsed Mojang & Fabric JSON objects,
     * an [InstalledJavaRuntime], and a [PreparedRenderer].
     */
    fun buildLaunchSpecFromJson(
        request: GameLaunchRequest,
        baseJson: JSONObject,
        fabricJson: JSONObject?,
        runtime: InstalledJavaRuntime,
        renderer: PreparedRenderer,
        useLwjgl34Override: Boolean? = null
    ): MinecraftLaunchSpec {
        val librariesDir = File(request.minecraftRootDir, "libraries")
        val assetsDir = File(request.minecraftRootDir, "assets")
        val internalBaseDir = jdkManager.runtimesDir.parentFile ?: jdkManager.runtimesDir
        val nativesDir = File(internalBaseDir, "natives/${runtime.abi.androidAbi}").apply { mkdirs() }
        val tmpDir = File(internalBaseDir, "tmp").apply { mkdirs() }
        request.instanceGameDir.mkdirs()

        val launchedVersionId = fabricJson?.optString("id")?.takeIf { it.isNotBlank() }
            ?: baseJson.optString("id").ifBlank { request.minecraftVersion }

        val mainClass = fabricJson?.optString("mainClass")?.takeIf { it.isNotBlank() }
            ?: baseJson.optString("mainClass").ifBlank { "net.minecraft.client.main.Main" }

        val assetIndexId = baseJson.optJSONObject("assetIndex")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: baseJson.optString("assets").ifBlank { request.minecraftVersion }

        val useLwjgl34 = useLwjgl34Override ?: requiresLwjgl34(baseJson, fabricJson)
        val androidLwjglJars = rendererManager.getAndroidLwjglJars(useLwjgl34)
        val skipDesktopLwjgl = androidLwjglJars.isNotEmpty()

        // Resolve and deduplicate Maven libraries (Fabric libraries take precedence over Vanilla)
        val resolvedLibraryMap = linkedMapOf<String, File>()

        if (fabricJson != null) {
            collectLibrariesFromJson(fabricJson.optJSONArray("libraries"), librariesDir, resolvedLibraryMap, skipDesktopLwjgl)
        }
        collectLibrariesFromJson(baseJson.optJSONArray("libraries"), librariesDir, resolvedLibraryMap, skipDesktopLwjgl)

        val clientJar = File(
            request.minecraftRootDir,
            "versions/${request.minecraftVersion}/${request.minecraftVersion}.jar"
        )
        val classpathEntries = buildList {
            addAll(androidLwjglJars)
            addAll(resolvedLibraryMap.values)
            add(clientJar)
        }

        applyAndroidCompatibilityPatches(classpathEntries)

        val customVulkanDir = if (!request.useSystemVulkanDriver && !request.vulkanDriverLibPath.isNullOrBlank()) {
            File(request.vulkanDriverLibPath).parentFile?.takeIf { it.isDirectory }?.absolutePath
        } else {
            null
        }
        fun canonicalDirPath(dir: File): String =
            runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }

        val combinedLibPath = buildList {
            runtime.libJvmSo?.parentFile?.let { add(it) }
            addAll(runtime.libraryDirs)
            customVulkanDir?.let { add(File(it)) }
            add(renderer.lwjglNativesDir)
            add(renderer.nativeLibDir)
            add(nativesDir)
            appContext?.applicationInfo?.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
            val sysLibDir = if (runtime.abi == RuntimeAbi.ARM64 || runtime.abi == RuntimeAbi.X86_64) "lib64" else "lib"
            listOf(
                "/system/$sysLibDir",
                "/vendor/$sysLibDir",
                "/vendor/$sysLibDir/hw",
                "/system_ext/$sysLibDir",
                "/vendor/$sysLibDir/egl",
                "/odm/$sysLibDir",
            ).forEach { extraDir -> add(File(extraDir)) }
        }
            .filter { it.isDirectory }
            .map(::canonicalDirPath)
            .distinct()
            .joinToString(File.pathSeparator)

        val isOfflineToken = request.accessToken.isBlank() ||
            request.accessToken == "0" ||
            request.accessToken.equals("null", ignoreCase = true)

        val placeholders = mapOf(
            "auth_player_name" to request.username,
            "version_name" to launchedVersionId,
            "game_directory" to request.instanceGameDir.absolutePath,
            "assets_root" to assetsDir.absolutePath,
            "game_assets" to assetsDir.absolutePath,
            "assets_index_name" to assetIndexId,
            "auth_uuid" to request.uuid,
            "auth_access_token" to request.accessToken,
            "auth_session" to request.accessToken,
            "clientid" to "0",
            "auth_xuid" to "0",
            "user_type" to if (isOfflineToken) "legacy" else "msa",
            "user_properties" to "{}",
            "version_type" to "Domrei-Launcher",
            "natives_directory" to nativesDir.absolutePath,
            "launcher_name" to "Domrei-Launcher",
            "launcher_version" to "1.0",
            "library_directory" to librariesDir.absolutePath,
            "classpath_separator" to File.pathSeparator,
            "classpath" to classpathEntries.joinToString(File.pathSeparator) { it.absolutePath },
            "resolution_width" to request.windowWidth.toString(),
            "resolution_height" to request.windowHeight.toString()
        )

        val extraArgs = request.extraJvmArgs.filter { it.isNotBlank() }
        val customSetsXms = extraArgs.any { it.startsWith("-Xms") }
        val customSetsXmx = extraArgs.any { it.startsWith("-Xmx") }
        val customSetsGc = extraArgs.any { arg ->
            arg == "-XX:+UseG1GC" ||
                arg == "-XX:+UseZGC" ||
                arg == "-XX:+UseShenandoahGC" ||
                arg == "-XX:+UseParallelGC" ||
                arg == "-XX:+UseSerialGC" ||
                arg == "-XX:+UseConcMarkSweepGC"
        }

        val effectiveMaxMemoryMb = request.maxMemoryMb.coerceAtLeast(256)
        val effectiveMinMemoryMb = request.minMemoryMb.coerceIn(128, effectiveMaxMemoryMb)

        val jvmArgs = mutableListOf<String>()
        if (!customSetsXms) {
            jvmArgs += "-Xms${effectiveMinMemoryMb}M"
        }
        if (!customSetsXmx) {
            jvmArgs += "-Xmx${effectiveMaxMemoryMb}M"
        }
        jvmArgs += MinecraftPerformanceOptimizer.buildOptimizedJvmFlags(
            runtime = runtime.version,
            maxMemoryMb = effectiveMaxMemoryMb,
            gcMode = request.jvmGcMode,
            extraArgs = extraArgs,
            customSetsGc = customSetsGc
        )
        val lwjglLibPath = listOf(renderer.lwjglNativesDir, renderer.nativeLibDir)
            .filter { it.isDirectory }
            .map(::canonicalDirPath)
            .distinct()
            .joinToString(File.pathSeparator)
        val execJavaHome = canonicalDirPath(runtime.execHomeDir)
        if (extraArgs.none { it.startsWith("-Djava.home=") }) {
            jvmArgs += "-Djava.home=$execJavaHome"
        }
        jvmArgs += "-Djava.library.path=$combinedLibPath"
        jvmArgs += "-Dorg.lwjgl.librarypath=${listOf(lwjglLibPath, combinedLibPath).filter { it.isNotEmpty() }.joinToString(File.pathSeparator)}"
        if (runtime.version == JavaRuntimeVersion.JRE_8) {
            jvmArgs += "-Djna.nosys=true"
        } else {
            jvmArgs += "-Djna.boot.library.path=$lwjglLibPath"
            jvmArgs += "-Djna.nosys=false"
        }
        jvmArgs += "-Dorg.lwjgl.system.SharedLibraryExtractPath=${nativesDir.absolutePath}"
        jvmArgs += "-Dorg.lwjgl.system.allocator=system"
        jvmArgs += "-Dorg.lwjgl.spvc.libname=spirv-cross-c-shared"
        jvmArgs += "-Dorg.lwjgl.freetype.libname=${File(renderer.lwjglNativesDir, "libfreetype.so").absolutePath}"
        jvmArgs += "-Dglfwstub.windowWidth=${request.windowWidth}"
        jvmArgs += "-Dglfwstub.windowHeight=${request.windowHeight}"
        jvmArgs += "-Ddomrei.window.width=${request.windowWidth}"
        jvmArgs += "-Ddomrei.window.height=${request.windowHeight}"
        jvmArgs += "-Dglfwstub.initEgl=false"
        jvmArgs += "-Djna.tmpdir=${tmpDir.absolutePath}"
        jvmArgs += "-Dio.netty.native.workdir=${tmpDir.absolutePath}"
        jvmArgs += "-Djava.io.tmpdir=${tmpDir.absolutePath}"
        jvmArgs += "-Duser.home=${request.instanceGameDir.absolutePath}"
        jvmArgs += "-Duser.dir=${request.instanceGameDir.absolutePath}"
        jvmArgs += "-Dos.name=Linux"
        jvmArgs += "-Dos.version=Android-${Build.VERSION.RELEASE ?: "14"}"
        jvmArgs += "-Doshi.os.linux.allowudev=false"
        jvmArgs += "-Doshi.os.linux.procfs.logwarning=false"
        jvmArgs += "-Djdk.lang.Process.launchMechanism=FORK"
        jvmArgs += "-Dminecraft.launcher.brand=Domrei-Launcher"
        jvmArgs += "-Dminecraft.launcher.version=1.0"
        val effectiveVsync = request.surfaceVsync
        val effectiveMaxFps = MinecraftPerformanceOptimizer.applyOptimalMinecraftOptions(
            gameDir = request.instanceGameDir,
            vsyncEnabled = effectiveVsync,
        )
        MinecraftPerformanceOptimizer.disableLegacyForgeSplash(request.instanceGameDir)
        jvmArgs += "-Dfml.earlyprogresswindow=false"
        if (extraArgs.none { it.startsWith("-Dfml.ignoreInvalidMinecraftCertificates=") }) {
            jvmArgs += "-Dfml.ignoreInvalidMinecraftCertificates=true"
        }
        if (extraArgs.none { it.startsWith("-Dfml.ignorePatchDiscrepancies=") }) {
            jvmArgs += "-Dfml.ignorePatchDiscrepancies=true"
        }
        if (extraArgs.none { it.startsWith("-Dloader.disable_forked_guis=") }) {
            jvmArgs += "-Dloader.disable_forked_guis=true"
        }
        if (extraArgs.none { it.startsWith("-Dcpu.name=") }) {
            jvmArgs += "-Dcpu.name=${MinecraftPerformanceOptimizer.detectDeviceSocName()}"
        }
        jvmArgs += "-Ddomrei.surfaceVsync=$effectiveVsync"
        if (extraArgs.none { it.startsWith("-Dsodium.checks.issue2561=") }) {
            jvmArgs += "-Dsodium.checks.issue2561=false"
        }

        renderer.jvmSystemProperties.forEach { (key, value) ->
            jvmArgs += "-D$key=$value"
        }
        if (request.useSystemVulkanDriver) {
            // Let LWJGL resolve Vulkan from the device's system driver (already on the
            // library path via /system/lib64 and /vendor/lib64) instead of a bundled one.
            jvmArgs += "-Dorg.lwjgl.vulkan.libname=libvulkan.so"
            jvmArgs += "-Ddomrei.system.vulkan=true"
        } else if (!request.vulkanDriverLibPath.isNullOrBlank()) {
            jvmArgs += "-Ddomrei.vulkan.driver=${request.vulkanDriverLibPath}"
        }

        val jsonJvmArgs = mutableListOf<String>()
        extractJsonArguments(baseJson.optJSONObject("arguments")?.optJSONArray("jvm"), placeholders, jsonJvmArgs)
        if (fabricJson != null) {
            extractJsonArguments(fabricJson.optJSONObject("arguments")?.optJSONArray("jvm"), placeholders, jsonJvmArgs)
        }

        // Filter out macOS/Windows-only flags and prevent Mojang's default -Djava.library.path from overwriting combinedLibPath
        val filteredJsonJvmArgs = jsonJvmArgs.filterNot { arg ->
            arg == "-XstartOnFirstThread" ||
                arg.startsWith("-Xdock:") ||
                arg.startsWith("-Djava.library.path=") ||
                arg.startsWith("-Djna.tmpdir=") ||
                arg.startsWith("-Dio.netty.native.workdir=") ||
                arg.startsWith("-Dorg.lwjgl.system.SharedLibraryExtractPath=") ||
                arg.contains("MojangTricksIntelDriversForPerformance")
        }
        jvmArgs += filteredJsonJvmArgs

        jvmArgs += extraArgs

        if (jvmArgs.none { it == "-cp" || it == "-classpath" }) {
            jvmArgs += "-cp"
            jvmArgs += placeholders.getValue("classpath")
        }

        val gameArgs = mutableListOf<String>()
        val baseGameArray = baseJson.optJSONObject("arguments")?.optJSONArray("game")
        if (baseGameArray != null) {
            extractJsonArguments(baseGameArray, placeholders, gameArgs)
        } else {
            val legacyArgs = baseJson.optString("minecraftArguments", "")
            if (legacyArgs.isNotBlank()) {
                legacyArgs.split(" ")
                    .filter { it.isNotBlank() }
                    .forEach { token -> gameArgs += substitutePlaceholders(token, placeholders) }
            }
        }
        if (fabricJson != null) {
            extractJsonArguments(fabricJson.optJSONObject("arguments")?.optJSONArray("game"), placeholders, gameArgs)
        }

        if ("--width" !in gameArgs) {
            gameArgs += "--width"
            gameArgs += request.windowWidth.toString()
        }
        if ("--height" !in gameArgs) {
            gameArgs += "--height"
            gameArgs += request.windowHeight.toString()
        }
        gameArgs += request.extraGameArgs

        val environment = linkedMapOf<String, String>()
        environment["HOME"] = request.instanceGameDir.absolutePath
        environment["JAVA_HOME"] = canonicalDirPath(runtime.execHomeDir)
        environment["TMPDIR"] = tmpDir.absolutePath
        environment["LD_LIBRARY_PATH"] = combinedLibPath
        environment["PATH"] = "${File(runtime.execHomeDir, "bin").absolutePath}:${System.getenv("PATH") ?: "/system/bin"}"
        environment["DOMREI_WINDOW_WIDTH"] = request.windowWidth.toString()
        environment["DOMREI_WINDOW_HEIGHT"] = request.windowHeight.toString()
        environment.putAll(
            MinecraftPerformanceOptimizer.buildGpuVendorEnvironment(
                vendor = MinecraftPerformanceOptimizer.detectDeviceGpuVendor(),
                rendererType = renderer.type,
                forceVsync = effectiveVsync,
                rendererId = renderer.environmentVars["DOMREI_RENDERER"] ?: renderer.type.id,
            )
        )
        environment.putAll(renderer.environmentVars)
        environment["DOMREI_SURFACE_VSYNC"] = if (effectiveVsync) "1" else "0"
        environment.putIfAbsent("ALSOFT_DRIVERS", "opensl")
        // Big/prime-core pinning is opt-in: the previous default forced every launch onto the
        // big cluster and a background thread kept rewriting affinity/priority for all process
        // threads, which caused periodic migration stalls and worse sustained clocks on throttled
        // devices. Let Android's EAS scheduler place Minecraft's render/GC/worker threads.
        environment.putIfAbsent("POJAV_BIG_CORE_AFFINITY", "0")
        environment.putIfAbsent("DOMREI_BIG_CORE_AFFINITY", "0")
        if (!effectiveVsync) {
            environment.putIfAbsent("vblank_mode", "0")
            environment.putIfAbsent("LIBGL_VSYNC", "0")
        }
        if (request.useSystemVulkanDriver) {
            environment["DOMREI_SYSTEM_VULKAN"] = "1"
            environment["POJAV_ZINK_PREFER_SYSTEM_DRIVER"] = "1"
            environment["POJAV_VULKAN_DRIVER"] = "system"
        } else if (!request.vulkanDriverLibPath.isNullOrBlank()) {
            environment["DOMREI_CUSTOM_VULKAN_LIB"] = request.vulkanDriverLibPath
            environment["POJAV_ZINK_PREFER_SYSTEM_DRIVER"] = "0"
            environment["POJAV_VULKAN_DRIVER"] = request.vulkanDriverLibPath
            environment["LIBVULKAN_FREEDRENO_PATH"] = request.vulkanDriverLibPath
            if (!request.vulkanIcdPath.isNullOrBlank()) {
                environment["VK_ICD_FILENAMES"] = request.vulkanIcdPath
                environment["VK_DRIVER_FILES"] = request.vulkanIcdPath
            }
        }

        return MinecraftLaunchSpec(
            instanceName = request.instanceName,
            versionId = launchedVersionId,
            minecraftVersion = request.minecraftVersion,
            mainClass = mainClass,
            assetIndexId = assetIndexId,
            runtime = runtime,
            renderer = renderer,
            gameDir = request.instanceGameDir,
            assetsDir = assetsDir,
            nativesDir = nativesDir,
            classpathEntries = classpathEntries,
            jvmArguments = jvmArgs,
            gameArguments = gameArgs,
            environment = environment,
            windowWidth = request.windowWidth,
            windowHeight = request.windowHeight,
            resolutionScale = request.resolutionScale.coerceIn(25, 200),
            ignoreNotch = request.ignoreNotch,
            useAngle = request.useAngle,
            useSystemVulkanDriver = request.useSystemVulkanDriver,
            vulkanDriverLibPath = if (request.useSystemVulkanDriver) null else request.vulkanDriverLibPath,
            vulkanIcdPath = if (request.useSystemVulkanDriver) null else request.vulkanIcdPath,
            useSurfaceViewRendering = request.useSurfaceViewRendering,
            sustainedPerformanceMode = request.sustainedPerformanceMode,
            surfaceVsync = effectiveVsync,
            targetFps = effectiveMaxFps
        )
    }

    /**
     * Prepares the runtime & renderer, builds the launch spec, and starts the Minecraft JVM
     * via [DomreiJvmService] (`dlopen` + `JLI_Launch` in `:jvm` process on Android).
     */
    suspend fun launchGame(
        request: GameLaunchRequest,
        scope: CoroutineScope,
        onLaunchGameActivity: (suspend (Context, Intent) -> Unit)? = null,
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): Result<MinecraftLaunchSpec> {
        val latestLogFile = logManager.startNewSession(request.instanceName)
        appendLog("[DomreiEngine] Log file: ${latestLogFile.absolutePath}")

        val specResult = prepareAndBuildLaunchSpec(request = request, onProgress = onProgress)
        val spec = specResult.getOrElse { return Result.failure(it) }

        return withContext(Dispatchers.IO) {
            runCatching {
                currentCoroutineContext().ensureActive()
                stopActiveGame()

                DomreiJliRunner.ensureRuntimeReadOnlyExecutablePermissions(spec.runtime.execHomeDir)
                DomreiJliRunner.enforceReadOnlyExecutablePermissions(spec.renderer.nativeLibDir)
                if (spec.renderer.lwjglNativesDir != spec.renderer.nativeLibDir) {
                    DomreiJliRunner.enforceReadOnlyExecutablePermissions(spec.renderer.lwjglNativesDir)
                }

                appendLog("[DomreiEngine] Launching OpenJDK via JLI_Launch: ${spec.runtime.libJliSo?.absolutePath ?: spec.runtime.javaExecutable.absolutePath}")
                appendLog("[DomreiEngine] Renderer: ${spec.renderer.type.displayName} (${spec.renderer.nativeLibFile.name})")
                appendLog("[DomreiEngine] Game Directory: ${spec.gameDir.absolutePath}")

                val context = appContext
                if (context != null) {
                    spec.gameDir.mkdirs()
                    val specFile = File(spec.gameDir, DomreiJvmService.SPEC_FILE_NAME)
                    val exitFile = File(spec.gameDir, DomreiJvmService.EXIT_FILE_NAME)

                    exitFile.delete()
                    specFile.writeText(DomreiJvmService.serializeLaunchSpec(spec).toString(2))

                    val initialLogPointer = if (latestLogFile.isFile) latestLogFile.length() else 0L

                    val gameActivityIntent = Intent(context, GameActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION
                        )
                        putExtra(DomreiJvmService.EXTRA_SPEC_FILE_PATH, specFile.absolutePath)
                        putExtra(DomreiJvmService.EXTRA_LOG_FILE_PATH, latestLogFile.absolutePath)
                    }
                    if (onLaunchGameActivity != null) {
                        withContext(kotlinx.coroutines.Dispatchers.Main) {
                            onLaunchGameActivity(context, gameActivityIntent)
                        }
                    } else {
                        context.startActivity(gameActivityIntent)
                    }

                    val activeLabel = spec.renderer.customDisplayName ?: spec.renderer.type.displayName
                    _status.value = GameEngineStatus(
                        state = GameEngineState.RUNNING,
                        stageMessage = "Running ${spec.instanceName} ($activeLabel)",
                        progress = 1.0f,
                        activeInstanceName = spec.instanceName,
                        activeRuntime = spec.runtime.version,
                        activeRenderer = spec.renderer.type,
                        activeRendererDisplayName = activeLabel
                    )

                    monitorJob = scope.launch(Dispatchers.IO) {
                        var filePointer = initialLogPointer
                        val pendingLines = mutableListOf<String>()
                        while (isActive) {
                            if (latestLogFile.isFile && latestLogFile.length() > filePointer) {
                                pendingLines.clear()
                                runCatching {
                                    filePointer = EngineLogManager.readNewLines(
                                        file = latestLogFile,
                                        fromPointer = filePointer,
                                        outLines = pendingLines,
                                    )
                                }
                                if (pendingLines.isNotEmpty()) {
                                    appendLogBatch(pendingLines, writeToLatestFile = false)
                                }
                            }
                            if (exitFile.isFile) {
                                val exitCode = runCatching { exitFile.readText().trim().toInt() }.getOrDefault(-1)
                                appendLog("[DomreiEngine] JVM exited with code $exitCode")
                                _status.value = _status.value.copy(
                                    state = if (exitCode == 0) GameEngineState.EXITED else GameEngineState.FAILED,
                                    stageMessage = if (exitCode == 0) {
                                        "${spec.instanceName} exited normally"
                                    } else {
                                        "${spec.instanceName} exited with code $exitCode"
                                    },
                                    exitCode = exitCode
                                )
                                break
                            }
                            delay(250L)
                        }
                    }
                } else {
                    val processBuilder = ProcessBuilder(spec.commandLine)
                        .directory(spec.gameDir)
                        .redirectErrorStream(true)

                    val procEnv = processBuilder.environment()
                    procEnv.putAll(spec.environment)

                    val process = processBuilder.start()
                    activeProcess = process

                    val activeLabel = spec.renderer.customDisplayName ?: spec.renderer.type.displayName
                    _status.value = GameEngineStatus(
                        state = GameEngineState.RUNNING,
                        stageMessage = "Running ${spec.instanceName} ($activeLabel)",
                        progress = 1.0f,
                        activeInstanceName = spec.instanceName,
                        activeRuntime = spec.runtime.version,
                        activeRenderer = spec.renderer.type,
                        activeRendererDisplayName = activeLabel
                    )

                    monitorJob = scope.launch(Dispatchers.IO) {
                        runCatching {
                            process.inputStream.bufferedReader().useLines { lines ->
                                lines.forEach { line ->
                                    appendLog(line)
                                }
                            }
                        }
                        val exitCode = runCatching { process.waitFor() }.getOrDefault(-1)
                        activeProcess = null
                        appendLog("[DomreiEngine] Process exited with code $exitCode")
                        _status.value = _status.value.copy(
                            state = if (exitCode == 0) GameEngineState.EXITED else GameEngineState.FAILED,
                            stageMessage = if (exitCode == 0) {
                                "${spec.instanceName} exited normally"
                            } else {
                                "${spec.instanceName} exited with code $exitCode"
                            },
                            exitCode = exitCode
                        )
                    }
                }

                spec
            }.onFailure { error ->
                if (error is CancellationException) throw error
                appendLog("[DomreiEngine] Launch error: ${error.message}")
                _status.value = _status.value.copy(
                    state = GameEngineState.FAILED,
                    stageMessage = error.message ?: "Failed to start JVM process",
                    errorMessage = error.message
                )
            }
        }
    }

    /** Resets preparation state to IDLE when a user cancels an in-flight runtime/renderer prepare job. */
    fun cancelPreparation() {
        val currentState = _status.value.state
        if (currentState == GameEngineState.PREPARING_RUNTIME ||
            currentState == GameEngineState.PREPARING_RENDERER ||
            currentState == GameEngineState.BUILDING_SPEC
        ) {
            appendLog("[DomreiEngine] Launch preparation cancelled by user")
            _status.value = GameEngineStatus()
        }
    }

    fun stopActiveGame() {
        monitorJob?.cancel()
        monitorJob = null
        appContext?.let { ctx ->
            runCatching {
                ctx.stopService(Intent(ctx, DomreiJvmService::class.java))
            }
        }
        activeProcess?.let { proc ->
            runCatching {
                proc.destroy()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && proc.isAlive) {
                    proc.destroyForcibly()
                }
            }
        }
        activeProcess = null
        if (_status.value.state == GameEngineState.RUNNING) {
            _status.value = _status.value.copy(
                state = GameEngineState.EXITED,
                stageMessage = "Game stopped by user"
            )
        }
    }

    private fun appendLog(line: String, writeToLatestFile: Boolean = true) {
        logManager.appendLogLine(line, writeToLatest = writeToLatestFile)
        synchronized(logLock) {
            if (logBuffer.size >= MAX_LOG_LINES) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(line)
            _logs.value = logBuffer.toList()
        }
    }

    private fun appendLogBatch(lines: List<String>, writeToLatestFile: Boolean = true) {
        if (lines.isEmpty()) return
        if (writeToLatestFile) {
            logManager.appendLogLines(lines, writeToLatest = true)
        }
        synchronized(logLock) {
            for (i in 0 until lines.size) {
                if (logBuffer.size >= MAX_LOG_LINES) {
                    logBuffer.removeFirst()
                }
                logBuffer.addLast(lines[i])
            }
            _logs.value = logBuffer.toList()
        }
    }

    private fun collectLibrariesFromJson(
        librariesArray: JSONArray?,
        librariesDir: File,
        outMap: MutableMap<String, File>,
        skipDesktopLwjgl: Boolean = false
    ) {
        if (librariesArray == null) return
        for (i in 0 until librariesArray.length()) {
            val libObj = librariesArray.optJSONObject(i) ?: continue
            if (!isLibraryAllowedOnAndroid(libObj.optJSONArray("rules"))) continue

            val name = libObj.optString("name", "")
            if (name.isBlank()) continue

            if (skipDesktopLwjgl && name.startsWith("org.lwjgl")) {
                continue
            }

            // Skip platform-specific desktop natives (windows, osx, linux-x86_64 GLFW, etc.)
            if (name.contains(":natives-windows") ||
                name.contains(":natives-macos") ||
                name.contains(":natives-osx") ||
                name.contains(":natives-linux")
            ) {
                continue
            }

            val key = mavenCoordinateKey(name)
            if (outMap.containsKey(key)) continue

            val artifactPath = libObj.optJSONObject("downloads")
                ?.optJSONObject("artifact")
                ?.optString("path")
                ?.takeIf { it.isNotBlank() }
                ?: mavenCoordsToRelativePath(name)

            if (artifactPath != null) {
                outMap[key] = File(librariesDir, artifactPath)
            }
        }
    }

    private fun extractJsonArguments(
        argsArray: JSONArray?,
        placeholders: Map<String, String>,
        outList: MutableList<String>
    ) {
        if (argsArray == null) return
        for (i in 0 until argsArray.length()) {
            when (val elem = argsArray.opt(i)) {
                is String -> {
                    val substituted = substitutePlaceholders(elem, placeholders)
                    if (!substituted.startsWith("\${")) {
                        outList += substituted
                    }
                }
                is JSONObject -> {
                    if (!isLibraryAllowedOnAndroid(elem.optJSONArray("rules"))) continue
                    val value = elem.opt("value")
                    when (value) {
                        is String -> {
                            val substituted = substitutePlaceholders(value, placeholders)
                            if (!substituted.startsWith("\${")) {
                                outList += substituted
                            }
                        }
                        is JSONArray -> {
                            for (j in 0 until value.length()) {
                                val str = value.optString(j, "")
                                if (str.isNotBlank()) {
                                    outList += substitutePlaceholders(str, placeholders)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun substitutePlaceholders(
        template: String,
        placeholders: Map<String, String>
    ): String {
        var result = template
        for ((key, value) in placeholders) {
            result = result.replace("\${$key}", value)
        }
        return result
    }

    private fun isLibraryAllowedOnAndroid(rulesArray: JSONArray?): Boolean {
        if (rulesArray == null || rulesArray.length() == 0) return true
        var allowed = false
        for (i in 0 until rulesArray.length()) {
            val rule = rulesArray.optJSONObject(i) ?: continue
            val action = rule.optString("action", "allow")
            val osObj = rule.optJSONObject("os")
            val featuresObj = rule.optJSONObject("features")
            if (featuresObj != null) {
                // Skip demo/custom quickPlay feature rules by default
                continue
            }
            val osMatches = if (osObj == null) {
                true
            } else {
                val osName = osObj.optString("name", "")
                osName.equals("linux", ignoreCase = true) || osName.equals("android", ignoreCase = true)
            }
            if (osMatches) {
                allowed = (action == "allow")
            }
        }
        return allowed
    }

    /**
     * Returns true when the Minecraft/Fabric version JSON declares LWJGL 3.4+ (`org.lwjgl:lwjgl-sdl`
     * or `org.lwjgl:lwjgl:3.4`+) instead of LWJGL 3.3.3.
     */
    fun requiresLwjgl34(baseJson: JSONObject, fabricJson: JSONObject? = null): Boolean {
        val arrays = listOfNotNull(fabricJson?.optJSONArray("libraries"), baseJson.optJSONArray("libraries"))
        for (array in arrays) {
            for (i in 0 until array.length()) {
                val name = array.optJSONObject(i)?.optString("name", "") ?: continue
                if (name.startsWith("org.lwjgl:lwjgl-sdl:")) {
                    return true
                }
                if (name.startsWith("org.lwjgl:lwjgl:") || name.startsWith("org.lwjgl:lwjgl-opengl:")) {
                    val version = name.split(":").getOrNull(2)?.substringBefore('-') ?: continue
                    val parts = version.split(".")
                    val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
                    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    if (major > 3 || (major == 3 && minor >= 4)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun mavenCoordinateKey(coords: String): String {
        val parts = coords.split(":")
        if (parts.size < 3) return coords
        val group = parts[0]
        val artifact = parts[1]
        val classifier = if (parts.size >= 4) ":${parts[3]}" else ""
        return "$group:$artifact$classifier"
    }

    private fun mavenCoordsToRelativePath(coords: String): String? {
        val parts = coords.split(":")
        if (parts.size < 3) return null
        val groupPath = parts[0].replace('.', '/')
        val artifact = parts[1]
        val version = parts[2]
        val classifier = if (parts.size >= 4) "-${parts[3]}" else ""
        return "$groupPath/$artifact/$version/$artifact-$version$classifier.jar"
    }

    /**
     * Patches desktop-specific classes in LWJGL, OSHI, Text2Speech, and Authlib jars on the
     * resolved classpath using the Android-compatible override classes bundled in
     * `00-domrei-glfw-bridge.jar`. This ensures compatibility even when a modloader (e.g. Fabric Knot)
     * loads library classes from their original jar CodeSource.
     */
    internal fun applyAndroidCompatibilityPatches(classpathEntries: List<File>) {
        val bridgeJar = classpathEntries.firstOrNull {
            it.name.contains("domrei-glfw-bridge") && it.isFile
        } ?: return

        restoreCorruptedLegacyJars(classpathEntries, bridgeJar)

        val isLwjgl34 = classpathEntries.any {
            it.name.startsWith("lwjgl-3.4.") || it.name.startsWith("lwjgl-sdl")
        }

        // Fast-path check: inspect jar patch markers before decompressing any class bytes from bridgeJar.
        val jarsNeedingPatch = mutableListOf<File>()
        val jarMarkers = HashMap<File, File>(8)
        for (jarFile in classpathEntries) {
            if (!jarFile.isFile || jarFile == bridgeJar) continue
            if (!isCompatibilityPatchCandidate(jarFile.name, isLwjgl34)) continue
            val markerFile = File(jarFile.parentFile, "${jarFile.name}.$PATCH_MARKER_SUFFIX")
            val expectedMarker = computePatchMarkerValue(jarFile)
            val alreadyPatched = markerFile.isFile && runCatching {
                markerFile.readText().trim() == expectedMarker
            }.getOrDefault(false)
            if (!alreadyPatched) {
                jarsNeedingPatch += jarFile
                jarMarkers[jarFile] = markerFile
            }
        }

        val bridgeSyncMarker = File(bridgeJar.parentFile, "${bridgeJar.name}.domrei_lwjgl34_marker")
        val bridgeNeedsSync = if (isLwjgl34) {
            val expectedBridgeMarker = computePatchMarkerValue(bridgeJar)
            !(bridgeSyncMarker.isFile && runCatching { bridgeSyncMarker.readText().trim() == expectedBridgeMarker }.getOrDefault(false))
        } else {
            false
        }
        if (jarsNeedingPatch.isEmpty() && !bridgeNeedsSync) {
            return
        }

        val overrideEntries = mutableMapOf<String, ByteArray>()
        val openGl34Entries = mutableMapOf<String, ByteArray>()
        val vulkan34Entries = mutableMapOf<String, ByteArray>()
        val sdlBridgeEntries = mutableMapOf<String, ByteArray>()
        val glfwBridgeEntries = mutableMapOf<String, ByteArray>()
        runCatching {
            ZipFile(bridgeJar).use { zip ->
                val standardNames = listOf(
                    "org/lwjgl/system/Library.class",
                    "org/lwjgl/opengl/PojavRendererInit.class",
                    "org/lwjgl/opengl/GL31.class",
                    "org/lwjgl/opengl/GL31C.class",
                    "org/lwjgl/opengl/GL32.class",
                    "org/lwjgl/opengl/GL32C.class",
                    "oshi/hardware/platform/linux/LinuxCentralProcessor.class"
                )
                for (name in standardNames) {
                    val entry = zip.getEntry(name) ?: continue
                    zip.getInputStream(entry).use { input ->
                        overrideEntries[name] = input.readBytes()
                    }
                }

                // LWJGL 3.4.1 OpenGL patch (uses glDeleteSync instead of 3.3.3's nglDeleteSync)
                overrideEntries["org/lwjgl/opengl/PojavRendererInit.class"]?.let { bytes ->
                    openGl34Entries["org/lwjgl/opengl/PojavRendererInit.class"] = bytes
                }
                zip.getEntry("patches/opengl34/org/lwjgl/opengl/GL32C.class")?.let { entry ->
                    zip.getInputStream(entry).use { input ->
                        openGl34Entries["org/lwjgl/opengl/GL32C.class"] = input.readBytes()
                    }
                }
                zip.getEntry("patches/vulkan34/org/lwjgl/vulkan/VK.class")?.let { entry ->
                    zip.getInputStream(entry).use { input ->
                        vulkan34Entries["org/lwjgl/vulkan/VK.class"] = input.readBytes()
                    }
                }

                // LWJGL 3.4.1 Pure-Java SDL3 + Domrei EGL/input bridge classes (read shared entries once)
                val allEntries = zip.entries()
                while (allEntries.hasMoreElements()) {
                    val entry = allEntries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".class")) continue
                    val entryName = entry.name
                    val inSdl = entryName.startsWith("org/lwjgl/sdl/") ||
                        entryName.startsWith("org/lwjgl/domrei/") ||
                        entryName == "org/lwjgl/glfw/CallbackBridge.class"
                    val inGlfw = entryName == "org/lwjgl/glfw/GLFW.class" ||
                        entryName == "org/lwjgl/glfw/GLFW\$Functions.class" ||
                        entryName == "org/lwjgl/glfw/GLFWWindowProperties.class" ||
                        entryName == "org/lwjgl/glfw/CallbackBridge.class" ||
                        entryName.startsWith("org/lwjgl/domrei/")
                    if (!inSdl && !inGlfw) continue
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    if (inSdl) sdlBridgeEntries[entryName] = bytes
                    if (inGlfw) glfwBridgeEntries[entryName] = bytes
                }

                // Text2Speech patch (modern only)
                val narratorEntry = zip.getEntry("patches/text2speech/com/mojang/text2speech/NarratorLinux.class")
                    ?: zip.getEntry("com/mojang/text2speech/NarratorLinux.class")
                narratorEntry?.let { entry ->
                    zip.getInputStream(entry).use { input ->
                        overrideEntries["com/mojang/text2speech/NarratorLinux.class"] = input.readBytes()
                    }
                }

                // Modern Authlib patch (only applied to authlib >= 3.x, never placed on root classpath)
                val authlibNames = listOf(
                    "com/mojang/authlib/yggdrasil/YggdrasilAuthenticationService.class",
                    "com/mojang/authlib/yggdrasil/YggdrasilAuthenticationService$1.class"
                )
                for (name in authlibNames) {
                    val patchEntry = zip.getEntry("patches/authlib/$name") ?: zip.getEntry(name) ?: continue
                    zip.getInputStream(patchEntry).use { input ->
                        overrideEntries[name] = input.readBytes()
                    }
                }
            }
        }
        if (overrideEntries.isEmpty() &&
            openGl34Entries.isEmpty() &&
            vulkan34Entries.isEmpty() &&
            sdlBridgeEntries.isEmpty() &&
            glfwBridgeEntries.isEmpty()
        ) {
            return
        }

        if (bridgeNeedsSync) {
            openGl34Entries["org/lwjgl/opengl/GL32C.class"]?.let { gl32c34Bytes ->
                val needsBridgeUpdate = runCatching {
                    ZipFile(bridgeJar).use { zip ->
                        val existing = zip.getEntry("org/lwjgl/opengl/GL32C.class")
                            ?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }
                        existing == null || !existing.contentEquals(gl32c34Bytes)
                    }
                }.getOrDefault(false)
                if (needsBridgeUpdate) {
                    runCatching {
                        rewriteJarEntries(bridgeJar, mapOf("org/lwjgl/opengl/GL32C.class" to gl32c34Bytes))
                    }
                }
            }
            runCatching { bridgeSyncMarker.writeText(computePatchMarkerValue(bridgeJar)) }
        }

        if (jarsNeedingPatch.isEmpty()) return

        val merged34Entries = linkedMapOf<String, ByteArray>().apply {
            putAll(openGl34Entries)
            putAll(vulkan34Entries)
            putAll(glfwBridgeEntries)
            putAll(sdlBridgeEntries)
        }
        val merged33Entries = linkedMapOf<String, ByteArray>().apply {
            putAll(overrideEntries.filterKeys { it.startsWith("org/lwjgl/opengl/") })
            putAll(glfwBridgeEntries)
            putAll(sdlBridgeEntries.filterKeys { it.startsWith("org/lwjgl/domrei/") })
        }

        for (jarFile in jarsNeedingPatch) {
            val name = jarFile.name
            val patchesForJar: MutableMap<String, ByteArray> = linkedMapOf<String, ByteArray>().apply {
                when {
                    name == "lwjgl.jar" && !isLwjgl34 -> putAll(overrideEntries.filterKeys { it.startsWith("org/lwjgl/system/") })
                    name.startsWith("lwjgl-3.4.") -> putAll(merged34Entries)
                    name.startsWith("lwjgl-3.") -> putAll(merged33Entries)
                    name.startsWith("lwjgl-glfw") -> putAll(glfwBridgeEntries)
                    name.startsWith("lwjgl-opengl") -> putAll(openGl34Entries)
                    name.startsWith("lwjgl-vulkan") -> putAll(vulkan34Entries)
                    name.startsWith("lwjgl-sdl") -> putAll(sdlBridgeEntries)
                    name.startsWith("oshi-core") -> putAll(overrideEntries.filterKeys { it.startsWith("oshi/") })
                    name.startsWith("text2speech") && !isLegacyText2SpeechJar(name) ->
                        putAll(overrideEntries.filterKeys { it.startsWith("com/mojang/text2speech/") })
                    name.startsWith("authlib") && !name.startsWith("authlib-1.") ->
                        putAll(overrideEntries.filterKeys { it.startsWith("com/mojang/authlib/") })
                }
            }
            val removeEntries: Set<String> = if (name.startsWith("text2speech") && !isLegacyText2SpeechJar(name)) {
                LEGACY_NARRATOR_INNER_CLASSES
            } else {
                emptySet()
            }
            val isOshiCore = name.startsWith("oshi-core")
            if (patchesForJar.isEmpty() && !isOshiCore) continue

            if (isOshiCore) {
                addOshiWarningDowngradePatches(jarFile, patchesForJar)
            }
            if (patchesForJar.isEmpty()) continue

            val markerFile = jarMarkers[jarFile] ?: continue
            runCatching {
                if (rewriteJarEntries(jarFile, patchesForJar, removeEntries)) {
                    clearPatchMarkers(jarFile)
                    markerFile.writeText(computePatchMarkerValue(jarFile))
                }
            }
        }
    }

    private fun isCompatibilityPatchCandidate(name: String, isLwjgl34: Boolean): Boolean = when {
        name == "lwjgl.jar" -> !isLwjgl34
        name.startsWith("lwjgl-3.") ||
            name.startsWith("lwjgl-glfw") ||
            name.startsWith("lwjgl-opengl") ||
            name.startsWith("lwjgl-vulkan") ||
            name.startsWith("lwjgl-sdl") ||
            name.startsWith("oshi-core") -> true
        name.startsWith("text2speech") -> !isLegacyText2SpeechJar(name)
        name.startsWith("authlib") -> !name.startsWith("authlib-1.")
        else -> false
    }

    private fun replaceFileFromTemp(tempFile: File, targetFile: File) {
        targetFile.setWritable(true, true)
        if (!(targetFile.delete() && tempFile.renameTo(targetFile))) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    private fun rewriteJarEntries(
        jarFile: File,
        patchesForJar: Map<String, ByteArray>,
        removeEntries: Set<String> = emptySet(),
        stripSignatures: Boolean = true,
    ): Boolean {
        val tempJar = File(jarFile.parentFile, "${jarFile.name}.patching")
        ZipFile(jarFile).use { srcZip ->
            ZipOutputStream(FileOutputStream(tempJar)).use { zos ->
                val writtenNames = HashSet<String>()
                for ((entryName, bytes) in patchesForJar) {
                    zos.putNextEntry(ZipEntry(entryName))
                    zos.write(bytes)
                    zos.closeEntry()
                    writtenNames.add(entryName)
                }
                val entries = srcZip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val entryName = entry.name
                    if (writtenNames.contains(entryName) || removeEntries.contains(entryName)) continue
                    if (stripSignatures && entryName.startsWith("META-INF/") && (
                            entryName.endsWith(".SF") ||
                                entryName.endsWith(".RSA") ||
                                entryName.endsWith(".DSA") ||
                                entryName.endsWith(".EC")
                        )
                    ) {
                        continue
                    }
                    writtenNames.add(entryName)
                    val newEntry = ZipEntry(entryName)
                    zos.putNextEntry(newEntry)
                    if (!entry.isDirectory) {
                        srcZip.getInputStream(entry).use { input ->
                            input.copyTo(zos, bufferSize = 16 * 1024)
                        }
                    }
                    zos.closeEntry()
                }
            }
        }
        replaceFileFromTemp(tempJar, jarFile)
        return true
    }

    /**
     * Checks if a legacy jar (such as authlib-1.x or text2speech <= 1.11.x) was corrupted by an older
     * version of the launcher (e.g. patched with Java 17 bytecode or marked with a patch marker).
     * If corrupted, restores the authentic Mojang Java 8 jar / classes from `00-domrei-glfw-bridge.jar`.
     */
    internal fun restoreCorruptedLegacyJars(classpathEntries: List<File>, bridgeJar: File) {
        if (!bridgeJar.isFile) return

        val corruptedJars = classpathEntries.mapNotNull { jarFile ->
            if (!jarFile.isFile || jarFile == bridgeJar) return@mapNotNull null
            val name = jarFile.name
            val isLegacyAuthlib = name.startsWith("authlib-1.")
            val isLegacyText2Speech = isLegacyText2SpeechJar(name)
            if (!isLegacyAuthlib && !isLegacyText2Speech) return@mapNotNull null
            if (!isLegacyJarCorrupted(jarFile, maxAllowedMajorVersion = 52)) return@mapNotNull null
            jarFile to isLegacyAuthlib
        }
        if (corruptedJars.isEmpty()) return

        runCatching {
            ZipFile(bridgeJar).use { bridgeZip ->
                for ((jarFile, isLegacyAuthlib) in corruptedJars) {
                    val name = jarFile.name
                    appendLog("[DomreiEngine] Detected corrupted legacy library on disk: $name (healing...)")

                    // First attempt: clean full jar replacement if bundled
                    val cleanJarEntry = bridgeZip.getEntry("patches/clean-jars/$name")
                    if (cleanJarEntry != null) {
                        val tempJar = File(jarFile.parentFile, "$name.clean_tmp")
                        bridgeZip.getInputStream(cleanJarEntry).use { input ->
                            FileOutputStream(tempJar).use { output ->
                                input.copyTo(output, bufferSize = 16 * 1024)
                            }
                        }
                        replaceFileFromTemp(tempJar, jarFile)
                        clearPatchMarkers(jarFile)
                        appendLog("[DomreiEngine] Successfully restored official $name")
                        continue
                    }

                    // Second attempt: class-level replacement from legacy restore patch classes
                    val prefix = if (isLegacyAuthlib) "patches/authlib-legacy/" else "patches/text2speech-legacy/"
                    val restoreClasses = mutableMapOf<String, ByteArray>()
                    val entries = bridgeZip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (!entry.isDirectory && entry.name.startsWith(prefix) && entry.name.endsWith(".class")) {
                            val classPath = entry.name.removePrefix(prefix)
                            bridgeZip.getInputStream(entry).use { input ->
                                restoreClasses[classPath] = input.readBytes()
                            }
                        }
                    }

                    if (restoreClasses.isNotEmpty()) {
                        rewriteJarEntries(
                            jarFile = jarFile,
                            patchesForJar = restoreClasses,
                            stripSignatures = false,
                        )
                        clearPatchMarkers(jarFile)
                        appendLog("[DomreiEngine] Successfully repaired classes in $name")
                    }
                }
            }
        }.onFailure { e ->
            appendLog("[DomreiEngine] Failed during legacy jar verification: ${e.message}")
        }
    }

    private fun isLegacyJarCorrupted(jarFile: File, maxAllowedMajorVersion: Int = 52): Boolean {
        val parent = jarFile.parentFile
        if (parent != null) {
            val hasStaleMarker = parent.listFiles { _, name ->
                name.startsWith("${jarFile.name}.domrei_patch_")
            }?.isNotEmpty() == true
            if (hasStaleMarker) return true
        }

        return runCatching {
            ZipFile(jarFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.name.endsWith(".class")) {
                        zip.getInputStream(entry).use { input ->
                            val header = ByteArray(8)
                            var read = 0
                            while (read < 8) {
                                val r = input.read(header, read, 8 - read)
                                if (r < 0) break
                                read += r
                            }
                            if (read == 8 &&
                                header[0] == 0xCA.toByte() &&
                                header[1] == 0xFE.toByte() &&
                                header[2] == 0xBA.toByte() &&
                                header[3] == 0xBE.toByte()
                            ) {
                                val major = (header[6].toInt() and 0xFF shl 8) or (header[7].toInt() and 0xFF)
                                if (major > maxAllowedMajorVersion) {
                                    return true
                                }
                            }
                        }
                    }
                }
                false
            }
        }.getOrDefault(false)
    }

    private fun computePatchMarkerValue(jarFile: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1")
        jarFile.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        val bytes = digest.digest()
        val hex = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = HEX_CHARS[v ushr 4]
            hex[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return "$PATCH_MARKER_SUFFIX:${String(hex)}"
    }

    private fun clearPatchMarkers(jarFile: File) {
        val parent = jarFile.parentFile ?: return
        parent.listFiles { _, name ->
            name.startsWith("${jarFile.name}.domrei_patch_")
        }?.forEach { it.delete() }
    }

    private fun addOshiWarningDowngradePatches(jarFile: File, targetPatches: MutableMap<String, ByteArray>) {
        runCatching {
            ZipFile(jarFile).use { zip ->
                val targets = listOf(
                    "oshi/util/FileUtil.class" to "File not found or not readable",
                    "oshi/software/os/linux/LinuxOperatingSystem.class" to "Did not find udev"
                )
                for ((entryName, msgSubstring) in targets) {
                    val entry = zip.getEntry(entryName) ?: continue
                    val orig = zip.getInputStream(entry).use { it.readBytes() }
                    val patched = downgradeOshiLoggerWarnToDebug(orig, msgSubstring)
                    if (patched != null) {
                        targetPatches[entryName] = patched
                    }
                }
            }
        }
    }

    companion object {
        private const val MAX_LOG_LINES = 250
        private const val PATCH_MARKER_SUFFIX = "domrei_patch_v12"
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        private val LEGACY_TEXT2SPEECH_PATTERN = Regex("""^text2speech-1\.(\d+)\b.*""")
        private val LEGACY_NARRATOR_INNER_CLASSES = setOf(
            "com/mojang/text2speech/NarratorLinux$1.class",
            "com/mojang/text2speech/NarratorLinux\$FliteLibrary.class",
            "com/mojang/text2speech/NarratorLinux\$FliteLibrary\$CmuUsKal16.class",
            "com/mojang/text2speech/NarratorLinux\$NarratorThread.class"
        )

        /**
         * Pre-1.12 Mojang `text2speech` versions (`1.10.3`, `1.11.3`) ship Java 8 bytecode and desktop Flite JNI.
         * Versions `1.12+` (such as `1.18.11` and `1.19.12`) use modern Java 17/21+ bytecode and must never
         * be downgraded or restored with legacy Flite classes.
         */
        internal fun isLegacyText2SpeechJar(fileName: String): Boolean {
            val match = LEGACY_TEXT2SPEECH_PATTERN.matchEntire(fileName) ?: return false
            val minor = match.groupValues[1].toIntOrNull() ?: return false
            return minor <= 11
        }

        /**
         * Rewrites `Logger.warn(...)` interface calls preceded by [messageSubstring] literal loads to
         * `Logger.debug(...)` with the matching descriptor in an OSHI class file without altering
         * constant pool layout, line tables, or method signatures across OSHI versions.
         * Returns the modified class bytes, or null if no changes were needed.
         */
        internal fun downgradeOshiLoggerWarnToDebug(classBytes: ByteArray, messageSubstring: String): ByteArray? {
            if (classBytes.size < 16 ||
                classBytes[0] != 0xCA.toByte() ||
                classBytes[1] != 0xFE.toByte() ||
                classBytes[2] != 0xBA.toByte() ||
                classBytes[3] != 0xBE.toByte()
            ) {
                return null
            }

            fun u1(pos: Int): Int = classBytes[pos].toInt() and 0xFF
            fun u2(pos: Int): Int = ((classBytes[pos].toInt() and 0xFF) shl 8) or (classBytes[pos + 1].toInt() and 0xFF)
            fun u4(pos: Int): Int =
                ((classBytes[pos].toInt() and 0xFF) shl 24) or
                    ((classBytes[pos + 1].toInt() and 0xFF) shl 16) or
                    ((classBytes[pos + 2].toInt() and 0xFF) shl 8) or
                    (classBytes[pos + 3].toInt() and 0xFF)

            var pos = 8
            val cpCount = u2(pos)
            pos += 2
            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            val stringUtf8Idx = IntArray(cpCount)
            val refClsIdx = IntArray(cpCount)
            val refNatIdx = IntArray(cpCount)
            val tags = IntArray(cpCount)

            var idx = 1
            while (idx < cpCount) {
                if (pos >= classBytes.size) return null
                val tag = u1(pos++)
                tags[idx] = tag
                when (tag) {
                    1 -> { // CONSTANT_Utf8
                        val len = u2(pos); pos += 2
                        if (pos + len > classBytes.size) return null
                        utf8[idx] = String(classBytes, pos, len, Charsets.UTF_8)
                        pos += len
                    }
                    3, 4 -> pos += 4
                    5, 6 -> {
                        pos += 8
                        idx++
                    }
                    7 -> {
                        classNameIdx[idx] = u2(pos)
                        pos += 2
                    }
                    8 -> {
                        stringUtf8Idx[idx] = u2(pos)
                        pos += 2
                    }
                    9, 10, 11, 12, 17, 18 -> {
                        refClsIdx[idx] = u2(pos)
                        refNatIdx[idx] = u2(pos + 2)
                        pos += 4
                    }
                    15 -> pos += 3
                    16, 19, 20 -> pos += 2
                    else -> return null
                }
                idx++
            }

            val targetStringCpIndices = HashSet<Int>()
            val warnByDesc = HashMap<String, Int>()
            val debugByDesc = HashMap<String, Int>()
            for (i in 1 until cpCount) {
                when (tags[i]) {
                    8 -> {
                        val s = utf8[stringUtf8Idx[i]]
                        if (s != null && s.contains(messageSubstring)) {
                            targetStringCpIndices.add(i)
                        }
                    }
                    11 -> { // CONSTANT_InterfaceMethodref
                        val clsName = utf8[classNameIdx[refClsIdx[i]]]
                        if (clsName == "org/slf4j/Logger") {
                            val nat = refNatIdx[i]
                            val mName = utf8[refClsIdx[nat]]
                            val mDesc = utf8[refNatIdx[nat]]
                            if (mName == "warn" && mDesc != null) warnByDesc[mDesc] = i
                            if (mName == "debug" && mDesc != null) debugByDesc[mDesc] = i
                        }
                    }
                }
            }

            val warnToDebugCp = HashMap<Int, Int>()
            for ((desc, warnIdx) in warnByDesc) {
                val debugIdx = debugByDesc[desc] ?: continue
                warnToDebugCp[warnIdx] = debugIdx
            }
            if (targetStringCpIndices.isEmpty() || warnToDebugCp.isEmpty()) return null

            // Skip access_flags, this_class, super_class, interfaces, fields
            if (pos + 8 > classBytes.size) return null
            pos += 6 // access_flags + this_class + super_class
            val ifCount = u2(pos); pos += 2 + ifCount * 2
            if (pos + 2 > classBytes.size) return null
            val fieldsCount = u2(pos); pos += 2
            for (f in 0 until fieldsCount) {
                if (pos + 8 > classBytes.size) return null
                pos += 6
                val attrCount = u2(pos); pos += 2
                for (a in 0 until attrCount) {
                    val attrLen = u4(pos + 2)
                    pos += 6 + attrLen
                }
            }
            if (pos + 2 > classBytes.size) return null
            val methodsCount = u2(pos); pos += 2

            val out = classBytes.copyOf()
            var changed = false

            fun stepInstructionLength(codeStart: Int, codeEnd: Int, pc: Int): Int {
                val op = u1(pc)
                return when (op) {
                    in 0x00..0x0f, in 0x1a..0x35, in 0x3b..0x83, in 0x85..0x98,
                    in 0xac..0xb1, 0xbe, 0xbf, 0xc2, 0xc3 -> 1
                    0x10, 0x12, in 0x15..0x19, in 0x36..0x3a, 0xa9, 0xbc -> 2
                    0x11, 0x13, 0x14, 0x84, in 0x99..0xa8, in 0xb2..0xb8,
                    0xbb, 0xbd, 0xc0, 0xc1, 0xc6, 0xc7 -> 3
                    0xc5 -> 4
                    0xb9, 0xba, 0xc8, 0xc9 -> 5
                    0xaa -> { // tableswitch
                        val rel = pc - codeStart
                        val pad = (4 - ((rel + 1) and 3)) and 3
                        val base = pc + 1 + pad
                        if (base + 12 > codeEnd) return codeEnd - pc
                        val low = u4(base + 4)
                        val high = u4(base + 8)
                        val count = if (high >= low) high - low + 1 else 0
                        1 + pad + 12 + count * 4
                    }
                    0xab -> { // lookupswitch
                        val rel = pc - codeStart
                        val pad = (4 - ((rel + 1) and 3)) and 3
                        val base = pc + 1 + pad
                        if (base + 8 > codeEnd) return codeEnd - pc
                        val npairs = u4(base + 4)
                        1 + pad + 8 + npairs * 8
                    }
                    0xc4 -> { // wide
                        if (pc + 1 >= codeEnd) 1 else if (u1(pc + 1) == 0x84) 6 else 4
                    }
                    else -> 1
                }.coerceAtLeast(1)
            }

            for (m in 0 until methodsCount) {
                if (pos + 8 > classBytes.size) break
                pos += 6
                val attrCount = u2(pos); pos += 2
                for (a in 0 until attrCount) {
                    val attrName = utf8[u2(pos)]
                    val attrLen = u4(pos + 2)
                    val attrStart = pos + 6
                    if (attrName == "Code" && attrStart + 8 <= classBytes.size) {
                        val codeLen = u4(attrStart + 4)
                        val codeStart = attrStart + 8
                        val codeEnd = (codeStart + codeLen).coerceAtMost(classBytes.size)
                        var pc = codeStart
                        var recentTargetStringAge = 99
                        while (pc < codeEnd) {
                            val op = u1(pc)
                            val insnLen = stepInstructionLength(codeStart, codeEnd, pc)
                            if (op == 0x12 && pc + 1 < codeEnd) { // ldc
                                if (targetStringCpIndices.contains(u1(pc + 1))) {
                                    recentTargetStringAge = 0
                                } else {
                                    recentTargetStringAge++
                                }
                            } else if (op == 0x13 && pc + 2 < codeEnd) { // ldc_w
                                if (targetStringCpIndices.contains(u2(pc + 1))) {
                                    recentTargetStringAge = 0
                                } else {
                                    recentTargetStringAge++
                                }
                            } else if (op == 0xb9 && pc + 4 < codeEnd) { // invokeinterface
                                val methodCp = u2(pc + 1)
                                val debugCp = warnToDebugCp[methodCp]
                                if (debugCp != null && recentTargetStringAge <= 4) {
                                    out[pc + 1] = ((debugCp ushr 8) and 0xFF).toByte()
                                    out[pc + 2] = (debugCp and 0xFF).toByte()
                                    changed = true
                                }
                                recentTargetStringAge = 99
                            } else {
                                recentTargetStringAge++
                            }
                            pc += insnLen
                        }
                    }
                    pos = attrStart + attrLen
                }
            }
            return if (changed) out else null
        }
    }
}
