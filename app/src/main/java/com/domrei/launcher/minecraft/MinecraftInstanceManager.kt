package com.domrei.launcher.minecraft

import android.content.Context
import androidx.compose.runtime.Immutable
import com.domrei.launcher.InstanceLoaderType
import com.domrei.launcher.LauncherInstance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class DownloadStageStatus {
    WAITING,
    DOWNLOADING,
    DONE,
    ERROR,
}

@Immutable
data class DownloadFileItem(
    val fileName: String,
    val sizeMb: Float,
    val progress: Float = 0f,
    val status: DownloadStageStatus = DownloadStageStatus.WAITING,
)

@Immutable
data class InstallProgressSnapshot(
    val progress: Float,
    val currentFileName: String,
    val downloadedMb: Float,
    val totalMb: Float,
    val speedMbPerSec: Float,
    val files: List<DownloadFileItem> = emptyList(),
    val isComplete: Boolean = false,
    val errorMessage: String? = null,
    val statusTitle: String? = null,
    val statusSubtitle: String? = null,
    val hasTransferMetrics: Boolean = false,
)

/**
 * Manages real persisted Minecraft instances on disk and downloads game files
 * (version JSON, client JAR, libraries, asset index, asset objects, and Fabric loader profile)
 * from the official Mojang and Fabric APIs.
 */
class MinecraftInstanceManager(
    val rootDir: File,
) {
    constructor(context: Context) : this(resolveDefaultRootDir(context))

    private val instancesDir: File get() = File(rootDir, "instances")
    private val instancesIndexFile: File get() = File(instancesDir, "instances.json")
    private val selectedInstanceFile: File get() = File(instancesDir, "selected_instance.txt")

    @Volatile
    private var baseDirectoriesEnsured = false

    private val instanceCacheLock = Any()
    private var cachedInstances: List<LauncherInstance>? = null
    private var cachedIndexLength = -1L
    private var cachedIndexModified = -1L

    private fun ensureBaseDirectories() {
        if (baseDirectoriesEnsured) return
        listOf(
            rootDir,
            instancesDir,
            File(rootDir, "versions"),
            File(rootDir, "libraries"),
            File(rootDir, "assets/indexes"),
            File(rootDir, "assets/objects"),
        ).forEach { dir ->
            if (!dir.exists()) dir.mkdirs()
        }
        baseDirectoriesEnsured = true
    }

    fun gameDirFor(instanceId: String): File = File(File(instancesDir, instanceId), "gamedir")

    fun loadInstances(): List<LauncherInstance> {
        val indexFile = instancesIndexFile
        val indexLength = indexFile.length()
        val indexModified = indexFile.lastModified()
        if (indexLength > 0L) {
            synchronized(instanceCacheLock) {
                val cached = cachedInstances
                if (cached != null && indexLength == cachedIndexLength && indexModified == cachedIndexModified) {
                    return cached
                }
            }
        }

        val loaded = LinkedHashMap<String, LauncherInstance>()

        if (indexFile.isFile) {
            runCatching {
                val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    parseInstanceJson(arr.getJSONObject(i))?.let { inst ->
                        loaded[inst.id] = inst
                    }
                }
            }
        }

        // An instance folder can outlive the index (an app reinstall, or a folder the player
        // kept): merge every instance.json the index does not name, then persist the recovered
        // entries so the list and selection survive the next launch too.
        var recovered = false
        if (instancesDir.isDirectory) {
            instancesDir.listFiles()?.forEach { dir ->
                if (dir.isDirectory) {
                    val file = File(dir, "instance.json")
                    if (file.isFile) {
                        runCatching {
                            parseInstanceJson(JSONObject(file.readText(Charsets.UTF_8)))?.let { inst ->
                                if (!loaded.containsKey(inst.id)) {
                                    loaded[inst.id] = inst
                                    recovered = true
                                }
                            }
                        }
                    }
                }
            }
        }
        if (recovered) writeInstancesIndex(loaded.values.toList())

        val fromIndex = indexFile.isFile && loaded.isNotEmpty()
        val bogusIds = loaded.keys.filter { id ->
            id.startsWith("launch_") || id.startsWith("jre_") || id.startsWith("renderer_")
        }
        if (bogusIds.isNotEmpty()) {
            bogusIds.forEach { id ->
                loaded.remove(id)
                File(instancesDir, id).deleteRecursively()
            }
            writeInstancesIndex(loaded.values.toList())
        }

        val result = if (fromIndex) loaded.values.toList() else loaded.values.sortedByDescending { it.createdAt }
        synchronized(instanceCacheLock) {
            cachedInstances = result
            cachedIndexLength = indexFile.length()
            cachedIndexModified = indexFile.lastModified()
        }
        return result
    }

    fun saveInstancesOrder(instances: List<LauncherInstance>) {
        writeInstancesIndex(instances)
    }

    fun saveInstance(instance: LauncherInstance) {
        val instDir = File(instancesDir, instance.id)
        if (!instDir.exists()) instDir.mkdirs()
        val gamedir = gameDirFor(instance.id)
        if (!gamedir.exists()) gamedir.mkdirs()

        val json = instanceToJson(instance)
        writeTextAtomic(File(instDir, "instance.json"), json.toString(2))

        val current = loadInstances().filterNot { it.id == instance.id }
        val updated = listOf(instance) + current
        writeInstancesIndex(updated)
    }

    fun removeInstance(instanceId: String) {
        val instDir = File(instancesDir, instanceId)
        if (instDir.exists()) {
            instDir.deleteRecursively()
        }
        val remaining = loadInstances().filterNot { it.id == instanceId }
        writeInstancesIndex(remaining)
        if (loadSelectedInstanceId() == instanceId) {
            saveSelectedInstanceId(remaining.firstOrNull()?.id.orEmpty())
        }
    }

    /** ID of the instance the user last selected, persisted next to the instance index. */
    fun loadSelectedInstanceId(): String = runCatching {
        if (selectedInstanceFile.isFile) selectedInstanceFile.readText(Charsets.UTF_8).trim() else ""
    }.getOrDefault("")

    fun saveSelectedInstanceId(instanceId: String) {
        runCatching {
            if (!instancesDir.exists()) instancesDir.mkdirs()
            writeTextAtomic(selectedInstanceFile, instanceId)
        }
    }

    private fun writeInstancesIndex(instances: List<LauncherInstance>) {
        if (!instancesDir.exists()) instancesDir.mkdirs()
        val arr = JSONArray()
        instances.forEach { arr.put(instanceToJson(it)) }
        val indexFile = instancesIndexFile
        writeTextAtomic(indexFile, arr.toString(2))
        synchronized(instanceCacheLock) {
            cachedInstances = instances.toList()
            cachedIndexLength = indexFile.length()
            cachedIndexModified = indexFile.lastModified()
        }
    }

    private fun instanceToJson(instance: LauncherInstance): JSONObject = JSONObject().apply {
        put("id", instance.id)
        put("name", instance.name)
        put("mcVersion", instance.mcVersion)
        put("loaderType", instance.loaderType.name)
        if (instance.loaderVersion != null) {
            put("loaderVersion", instance.loaderVersion)
        } else {
            put("loaderVersion", JSONObject.NULL)
        }
        put("createdAt", instance.createdAt)
        put("versionJsonPath", instance.versionJsonPath)
        put("clientJarPath", instance.clientJarPath)
        put("assetIndexId", instance.assetIndexId)
        put("mainClass", instance.mainClass)
    }

    private fun parseInstanceJson(json: JSONObject): LauncherInstance? {
        val id = json.optString("id").trim()
        val name = json.optString("name").trim()
        val mcVersion = json.optString("mcVersion").trim()
        if (id.isEmpty() || name.isEmpty() || mcVersion.isEmpty()) return null

        val loaderName = json.optString("loaderType", InstanceLoaderType.VANILLA.name)
        val loaderType = runCatching { InstanceLoaderType.valueOf(loaderName) }
            .getOrDefault(InstanceLoaderType.VANILLA)
        val rawLoaderVer = json.opt("loaderVersion")
        val loaderVersion = if (rawLoaderVer == null || rawLoaderVer == JSONObject.NULL) {
            null
        } else {
            rawLoaderVer.toString().takeIf { it.isNotBlank() }
        }

        return LauncherInstance(
            id = id,
            name = name,
            mcVersion = mcVersion,
            loaderType = loaderType,
            loaderVersion = loaderVersion,
            createdAt = json.optLong("createdAt", System.currentTimeMillis()),
            versionJsonPath = json.optString("versionJsonPath", ""),
            clientJarPath = json.optString("clientJarPath", ""),
            assetIndexId = json.optString("assetIndexId", ""),
            mainClass = json.optString("mainClass", ""),
        )
    }

    data class VerifyProgressUpdate(
        val fraction: Float,
        val currentFileName: String,
        val verifiedMb: Float,
        val totalMb: Float,
        val isDownloading: Boolean = false,
        val downloadedMb: Float = 0f,
        val totalDownloadMb: Float = 0f,
        val speedMbPerSec: Float = 0f,
        val missingFilesCount: Int = 0,
        val completedFilesCount: Int = 0,
    )

    private data class ArtifactCheckEntry(
        val artifact: DownloadArtifact,
        val fallbackSize: Long,
    )

    private data class ResolvedInstancePackage(
        val versionJsonRelPath: String,
        val versionJsonBytes: Long,
        val parsedVersion: ParsedVersionPackage,
        val parsedFabric: ParsedFabricProfile?,
        val fabricProfileBytes: Long,
        val assetIndexBytes: Long,
        val assetObjects: List<DownloadArtifact>,
    )

    /**
     * Resolves and validates the Mojang version JSON, optional Fabric profile JSON, and asset index,
     * downloading any missing or SHA-1-invalid descriptor files from the official APIs.
     */
    private suspend fun resolveInstancePackage(
        mcVersion: String,
        isFabric: Boolean,
        loaderVersion: String?,
        includeAssets: Boolean,
        preferCachedJsons: Boolean,
        onAssetIndexStart: (String) -> Unit = {},
        onDescriptorDownloading: (String, Long) -> Unit = { _, _ -> },
    ): ResolvedInstancePackage {
        val versionJsonRelPath = "versions/$mcVersion/$mcVersion.json"
        val versionJsonFile = File(rootDir, versionJsonRelPath)
        val cachedParsedVersion = if (preferCachedJsons && versionJsonFile.isFile && versionJsonFile.length() > 0L) {
            runCatching {
                OfficialMinecraftApi.parseVersionPackageJson(
                    mcVersion,
                    versionJsonFile.readText(Charsets.UTF_8),
                )
            }.getOrNull()
        } else {
            null
        }

        val (versionJsonBytes, parsedVersion) = if (cachedParsedVersion != null) {
            versionJsonFile.length() to cachedParsedVersion
        } else {
            val manifest = OfficialMinecraftApi.fetchVersionManifest().getOrThrow()
            val versionEntry = manifest.versions.firstOrNull { it.id == mcVersion }
                ?: error("Minecraft version $mcVersion not found in official manifest")
            val bytes = ensureJsonFile(
                targetFile = versionJsonFile,
                url = versionEntry.url,
                expectedSha1 = versionEntry.sha1.takeIf { it.isNotEmpty() },
                onDownloadDelta = { delta -> onDescriptorDownloading(versionJsonRelPath, delta) },
            )
            val parsed = OfficialMinecraftApi.parseVersionPackageJson(
                mcVersion,
                versionJsonFile.readText(Charsets.UTF_8),
            )
            bytes to parsed
        }

        var parsedFabric: ParsedFabricProfile? = null
        var fabricProfileBytes = 0L
        if (isFabric && !loaderVersion.isNullOrBlank()) {
            val fabricId = "fabric-loader-$loaderVersion-$mcVersion"
            val fabricRelPath = "versions/$fabricId/$fabricId.json"
            val fabricProfileFile = File(rootDir, fabricRelPath)
            val cachedParsedFabric = if (preferCachedJsons && fabricProfileFile.isFile && fabricProfileFile.length() > 0L) {
                runCatching {
                    OfficialMinecraftApi.parseFabricProfileJson(
                        fabricProfileFile.readText(Charsets.UTF_8),
                    )
                }.getOrNull()
            } else {
                null
            }
            if (cachedParsedFabric != null) {
                fabricProfileBytes = fabricProfileFile.length()
                parsedFabric = cachedParsedFabric
            } else {
                val fabricUrl = OfficialMinecraftApi.fabricProfileJsonUrl(mcVersion, loaderVersion)
                fabricProfileBytes = ensureJsonFile(
                    targetFile = fabricProfileFile,
                    url = fabricUrl,
                    expectedSha1 = null,
                    onDownloadDelta = { delta -> onDescriptorDownloading(fabricRelPath, delta) },
                )
                parsedFabric = OfficialMinecraftApi.parseFabricProfileJson(
                    fabricProfileFile.readText(Charsets.UTF_8),
                )
            }
        }

        val assetIndexRelPath = "assets/indexes/${parsedVersion.assetIndex.id}.json"
        val assetIndexFile = File(rootDir, assetIndexRelPath)
        onAssetIndexStart(assetIndexRelPath)

        val assetIndexBytes = ensureJsonFile(
            targetFile = assetIndexFile,
            url = parsedVersion.assetIndex.url,
            expectedSha1 = parsedVersion.assetIndex.sha1.takeIf { it.isNotEmpty() },
            onDownloadDelta = { delta -> onDescriptorDownloading(assetIndexRelPath, delta) },
        )
        val assetObjects = if (includeAssets) {
            OfficialMinecraftApi.parseAssetIndexJson(assetIndexFile.readText(Charsets.UTF_8))
        } else {
            emptyList()
        }

        return ResolvedInstancePackage(
            versionJsonRelPath = versionJsonRelPath,
            versionJsonBytes = versionJsonBytes,
            parsedVersion = parsedVersion,
            parsedFabric = parsedFabric,
            fabricProfileBytes = fabricProfileBytes,
            assetIndexBytes = assetIndexBytes,
            assetObjects = assetObjects,
        )
    }

    /**
     * Verifies all required game descriptors, client JAR, libraries, and asset objects on disk
     * against expected sizes and SHA-1 hashes. Any missing or corrupted files are collected in a
     * single integrity scan pass and downloaded concurrently with live byte and speed metrics.
     */
    suspend fun verifyAndRepairInstance(
        instance: LauncherInstance,
        includeAssets: Boolean = true,
        onProgress: (VerifyProgressUpdate) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        ensureBaseDirectories()
        runCatching {
            val isFabric = instance.loaderType == InstanceLoaderType.FABRIC &&
                !instance.loaderVersion.isNullOrBlank()
            val descriptorDownloading = AtomicBoolean(false)
            val descriptorDownloadedBytes = AtomicLong(0L)
            val descriptorStartMs = AtomicLong(0L)
            val descriptorPaths = Collections.synchronizedSet(LinkedHashSet<String>())

            onProgress(
                VerifyProgressUpdate(
                    fraction = 0.02f,
                    currentFileName = "versions/${instance.mcVersion}/${instance.mcVersion}.json",
                    verifiedMb = 0f,
                    totalMb = 1f,
                    isDownloading = false,
                ),
            )
            val resolved = resolveInstancePackage(
                mcVersion = instance.mcVersion,
                isFabric = isFabric,
                loaderVersion = instance.loaderVersion,
                includeAssets = includeAssets,
                preferCachedJsons = true,
                onAssetIndexStart = { assetIndexRelPath ->
                    onProgress(
                        VerifyProgressUpdate(
                            fraction = 0.04f,
                            currentFileName = assetIndexRelPath,
                            verifiedMb = 0f,
                            totalMb = 1f,
                            isDownloading = descriptorDownloading.get(),
                        ),
                    )
                },
                onDescriptorDownloading = { relPath, delta ->
                    descriptorDownloading.set(true)
                    descriptorStartMs.compareAndSet(0L, System.currentTimeMillis())
                    descriptorPaths.add(relPath)
                    val dlBytes = descriptorDownloadedBytes.addAndGet(delta).coerceAtLeast(0L)
                    val dlMb = dlBytes / (1024f * 1024f)
                    val elapsedSec = ((System.currentTimeMillis() - descriptorStartMs.get()).coerceAtLeast(100L)) / 1000f
                    val speed = (dlMb / elapsedSec).coerceAtLeast(0f)
                    val totalDlMb = dlMb.coerceAtLeast(0.05f)
                    onProgress(
                        VerifyProgressUpdate(
                            fraction = 0.04f,
                            currentFileName = relPath,
                            verifiedMb = dlMb,
                            totalMb = totalDlMb,
                            isDownloading = true,
                            downloadedMb = dlMb,
                            totalDownloadMb = totalDlMb,
                            speedMbPerSec = speed,
                            missingFilesCount = descriptorPaths.size.coerceAtLeast(1),
                            completedFilesCount = 0,
                        ),
                    )
                },
            )

            val fabricLibs = resolved.parsedFabric?.libraries.orEmpty()
            val mojangLibs = resolved.parsedVersion.libraries
            val assetObjects = resolved.assetObjects
            val clientTarget = File(rootDir, resolved.parsedVersion.clientJar.relativePath)

            val clientBytesTotal = resolved.parsedVersion.clientJar.sizeBytes
                .coerceAtLeast(clientTarget.length().coerceAtLeast(1L))
            val entries = buildList {
                add(ArtifactCheckEntry(resolved.parsedVersion.clientJar, clientBytesTotal))
                fabricLibs.forEach { add(ArtifactCheckEntry(it, 16_384L)) }
                mojangLibs.forEach { add(ArtifactCheckEntry(it, 16_384L)) }
                if (includeAssets) {
                    assetObjects.forEach { add(ArtifactCheckEntry(it, 1_024L)) }
                }
            }.distinctBy { it.artifact.relativePath }

            val totalBytesPlanned = entries.sumOf {
                it.artifact.sizeBytes.coerceAtLeast(it.fallbackSize)
            }.coerceAtLeast(1L)

            val checkedBytes = AtomicLong(0L)
            val missingEntries = Collections.synchronizedList(mutableListOf<ArtifactCheckEntry>())
            val lastScanEmitMs = AtomicLong(0L)

            fun reportScan(itemName: String, force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (force) {
                    lastScanEmitMs.set(now)
                } else {
                    val prev = lastScanEmitMs.get()
                    if (now - prev < 50L || !lastScanEmitMs.compareAndSet(prev, now)) return
                }
                val done = checkedBytes.get().coerceAtMost(totalBytesPlanned)
                val fraction = (0.05f + (done.toDouble() / totalBytesPlanned.toDouble()).toFloat() * 0.94f)
                    .coerceIn(0.05f, 0.99f)
                onProgress(
                    VerifyProgressUpdate(
                        fraction = fraction,
                        currentFileName = itemName,
                        verifiedMb = done / (1024f * 1024f),
                        totalMb = bytesToMb(totalBytesPlanned),
                        isDownloading = false,
                    ),
                )
            }

            reportScan(resolved.parsedVersion.clientJar.displayName, force = true)
            runWorkerPool(entries, maxConcurrency = 16) { entry, workerDigest, workerBuffer ->
                val targetFile = File(rootDir, entry.artifact.relativePath)
                val plannedSize = entry.artifact.sizeBytes.coerceAtLeast(entry.fallbackSize)
                if (isValidCachedFile(
                        file = targetFile,
                        expectedSha1 = entry.artifact.sha1,
                        expectedSize = entry.artifact.sizeBytes,
                        reusableDigest = workerDigest,
                        reusableBuffer = workerBuffer,
                    )
                ) {
                    checkedBytes.addAndGet(targetFile.length().coerceAtLeast(plannedSize))
                } else {
                    missingEntries.add(entry)
                    checkedBytes.addAndGet(plannedSize)
                }
                reportScan(entry.artifact.displayName)
            }

            if (missingEntries.isNotEmpty()) {
                val missingSnapshot = missingEntries.toList()
                val missingCount = missingSnapshot.size
                val missingBytesTotal = missingSnapshot.sumOf {
                    it.artifact.sizeBytes.coerceAtLeast(it.fallbackSize)
                }.coerceAtLeast(1L)
                val downloadStartMs = System.currentTimeMillis()
                val downloadedBytes = AtomicLong(0L)
                val completedFiles = AtomicInteger(0)
                val lastDownloadEmitMs = AtomicLong(0L)

                fun reportDownload(itemName: String, force: Boolean = false) {
                    val now = System.currentTimeMillis()
                    if (force) {
                        lastDownloadEmitMs.set(now)
                    } else {
                        val prev = lastDownloadEmitMs.get()
                        if (now - prev < 50L || !lastDownloadEmitMs.compareAndSet(prev, now)) return
                    }
                    val dlBytes = downloadedBytes.get().coerceAtLeast(0L)
                    val dlMb = dlBytes / (1024f * 1024f)
                    val totalDlMb = bytesToMb(missingBytesTotal).coerceAtLeast(dlMb)
                    val elapsedSec = ((now - downloadStartMs).coerceAtLeast(100L)) / 1000f
                    val speed = (dlMb / elapsedSec).coerceAtLeast(0f)
                    val dlFraction = (dlBytes.toDouble() / missingBytesTotal.toDouble())
                        .toFloat()
                        .coerceIn(0f, 0.999f)
                    onProgress(
                        VerifyProgressUpdate(
                            fraction = dlFraction,
                            currentFileName = itemName,
                            verifiedMb = dlMb,
                            totalMb = totalDlMb,
                            isDownloading = true,
                            downloadedMb = dlMb,
                            totalDownloadMb = totalDlMb,
                            speedMbPerSec = speed,
                            missingFilesCount = missingCount,
                            completedFilesCount = completedFiles.get().coerceAtMost(missingCount),
                        ),
                    )
                }

                reportDownload(missingSnapshot.first().artifact.displayName, force = true)
                val concurrency = if (missingCount > 16) 16 else 8
                runWorkerPool(missingSnapshot, maxConcurrency = concurrency) { entry, workerDigest, workerBuffer ->
                    val targetFile = File(rootDir, entry.artifact.relativePath)
                    downloadArtifactWithRetry(
                        artifact = entry.artifact,
                        targetFile = targetFile,
                        skipInitialCacheCheck = true,
                        reusableDigest = workerDigest,
                        reusableBuffer = workerBuffer,
                        onBytesDelta = { delta ->
                            if (delta > 0L && entry.artifact.sizeBytes <= 0L) {
                                downloadedBytes.addAndGet(delta.coerceAtMost(entry.fallbackSize))
                            } else {
                                downloadedBytes.addAndGet(delta)
                            }
                            reportDownload(entry.artifact.displayName)
                        },
                    )
                    completedFiles.incrementAndGet()
                    reportDownload(entry.artifact.displayName, force = true)
                }

                val finalTotalMb = bytesToMb(missingBytesTotal).coerceAtLeast(
                    downloadedBytes.get() / (1024f * 1024f),
                )
                val elapsedSec = ((System.currentTimeMillis() - downloadStartMs).coerceAtLeast(100L)) / 1000f
                onProgress(
                    VerifyProgressUpdate(
                        fraction = 1f,
                        currentFileName = instance.name,
                        verifiedMb = finalTotalMb,
                        totalMb = finalTotalMb,
                        isDownloading = true,
                        downloadedMb = finalTotalMb,
                        totalDownloadMb = finalTotalMb,
                        speedMbPerSec = (finalTotalMb / elapsedSec).coerceAtLeast(0f),
                        missingFilesCount = missingCount,
                        completedFilesCount = missingCount,
                    ),
                )
            } else {
                val hadDescriptorDownload = descriptorDownloading.get()
                val descriptorMb = descriptorDownloadedBytes.get() / (1024f * 1024f)
                onProgress(
                    VerifyProgressUpdate(
                        fraction = 1f,
                        currentFileName = instance.name,
                        verifiedMb = totalBytesPlanned / (1024f * 1024f),
                        totalMb = bytesToMb(totalBytesPlanned),
                        isDownloading = hadDescriptorDownload,
                        downloadedMb = descriptorMb,
                        totalDownloadMb = if (hadDescriptorDownload) descriptorMb.coerceAtLeast(0.05f) else 0f,
                        missingFilesCount = if (hadDescriptorDownload) descriptorPaths.size.coerceAtLeast(1) else 0,
                        completedFilesCount = if (hadDescriptorDownload) descriptorPaths.size.coerceAtLeast(1) else 0,
                    ),
                )
            }
        }
    }

    /**
     * Downloads all official Minecraft (and optional Fabric) files for the requested instance
     * and persists it on disk.
     */
    suspend fun installInstance(
        taskId: String,
        instanceName: String,
        loaderType: InstanceLoaderType,
        mcVersion: String,
        loaderVersion: String?,
        includeAssets: Boolean = true,
        onProgress: (InstallProgressSnapshot) -> Unit,
    ): Result<LauncherInstance> = withContext(Dispatchers.IO) {
        ensureBaseDirectories()
        val startTimeMs = System.currentTimeMillis()
        val stages = mutableListOf(
            DownloadFileItem("versions/$mcVersion/$mcVersion.json", 0.2f, 0f, DownloadStageStatus.DOWNLOADING),
            DownloadFileItem("versions/$mcVersion/$mcVersion.jar", 25.0f, 0f, DownloadStageStatus.WAITING),
            DownloadFileItem("libraries/ (resolving…)", 20.0f, 0f, DownloadStageStatus.WAITING),
            DownloadFileItem("assets/indexes/ (resolving…)", 0.5f, 0f, DownloadStageStatus.WAITING),
        )
        if (includeAssets) {
            stages.add(DownloadFileItem("assets/objects/ (resolving…)", 200.0f, 0f, DownloadStageStatus.WAITING))
        }
        val isFabric = loaderType == InstanceLoaderType.FABRIC && !loaderVersion.isNullOrBlank()
        if (isFabric) {
            stages.add(
                DownloadFileItem(
                    "fabric-loader-$loaderVersion-$mcVersion",
                    2.0f,
                    0f,
                    DownloadStageStatus.WAITING,
                ),
            )
        }

        val versionJsonIdx = 0
        val clientJarIdx = 1
        val librariesIdx = 2
        val assetIndexIdx = 3
        val assetsObjectsIdx = if (includeAssets) 4 else -1
        val fabricIdx = if (isFabric) (if (includeAssets) 5 else 4) else -1

        var totalBytesPlanned = 1L
        val downloadedBytesAtomic = AtomicLong(0L)
        val lastEmitTimeMs = AtomicLong(0L)

        fun emitSnapshot(
            currentFile: String,
            force: Boolean = false,
            isComplete: Boolean = false,
            errorMsg: String? = null,
        ) {
            val now = System.currentTimeMillis()
            if (force) {
                lastEmitTimeMs.set(now)
            } else {
                val prev = lastEmitTimeMs.get()
                if (now - prev < 50L || !lastEmitTimeMs.compareAndSet(prev, now)) return
            }

            val downloaded = downloadedBytesAtomic.get().coerceAtMost(totalBytesPlanned)
            val overallProgress = if (isComplete) {
                1f
            } else {
                (downloaded.toDouble() / totalBytesPlanned.coerceAtLeast(1L).toDouble())
                    .toFloat()
                    .coerceIn(0f, 0.999f)
            }
            val elapsedSec = ((now - startTimeMs).coerceAtLeast(100L)) / 1000f
            val downloadedMb = downloaded / (1024f * 1024f)
            val totalMb = totalBytesPlanned / (1024f * 1024f)
            val speedMbPerSec = (downloadedMb / elapsedSec).coerceAtLeast(0f)

            onProgress(
                InstallProgressSnapshot(
                    progress = overallProgress,
                    currentFileName = currentFile,
                    downloadedMb = downloadedMb,
                    totalMb = totalMb.coerceAtLeast(downloadedMb),
                    speedMbPerSec = speedMbPerSec,
                    files = stages.toList(),
                    isComplete = isComplete,
                    errorMessage = errorMsg,
                    statusSubtitle = when {
                        isFabric -> "Fabric $loaderVersion • $mcVersion"
                        loaderType == InstanceLoaderType.HORIZON -> "Horizon • $mcVersion"
                        else -> "Vanilla • $mcVersion"
                    },
                    hasTransferMetrics = true,
                ),
            )
        }

        val result = runCatching {
            emitSnapshot("versions/$mcVersion/$mcVersion.json", force = true)

            // 1-4. Resolve & verify version JSON, optional Fabric profile, and assetIndex JSON
            var latestResolvedAssetIndexPath = "assets/indexes/..."
            val resolved = resolveInstancePackage(
                mcVersion = mcVersion,
                isFabric = isFabric,
                loaderVersion = loaderVersion,
                includeAssets = includeAssets,
                preferCachedJsons = false,
                onAssetIndexStart = { assetIndexRelPath ->
                    latestResolvedAssetIndexPath = assetIndexRelPath
                    stages[versionJsonIdx] = DownloadFileItem(
                        fileName = "versions/$mcVersion/$mcVersion.json",
                        sizeMb = bytesToMb(File(rootDir, "versions/$mcVersion/$mcVersion.json").length().coerceAtLeast(1L)),
                        progress = 1f,
                        status = DownloadStageStatus.DONE,
                    )
                    stages[assetIndexIdx] = DownloadFileItem(
                        fileName = assetIndexRelPath,
                        sizeMb = 0.5f,
                        progress = 0.2f,
                        status = DownloadStageStatus.DOWNLOADING,
                    )
                    emitSnapshot(assetIndexRelPath, force = true)
                },
            )
            val versionJsonRelPath = resolved.versionJsonRelPath
            val versionJsonBytes = resolved.versionJsonBytes
            val parsedVersion = resolved.parsedVersion
            val parsedFabric = resolved.parsedFabric
            val fabricProfileBytes = resolved.fabricProfileBytes
            val assetIndexRelPath = latestResolvedAssetIndexPath
            val assetIndexBytes = resolved.assetIndexBytes
            val assetObjects = resolved.assetObjects

            stages[versionJsonIdx] = DownloadFileItem(
                fileName = versionJsonRelPath,
                sizeMb = bytesToMb(versionJsonBytes),
                progress = 1f,
                status = DownloadStageStatus.DONE,
            )
            stages[assetIndexIdx] = DownloadFileItem(
                fileName = assetIndexRelPath,
                sizeMb = bytesToMb(assetIndexBytes),
                progress = 1f,
                status = DownloadStageStatus.DONE,
            )

            // 5. Compute exact planned byte sizes across all stages
            val clientBytesTotal = parsedVersion.clientJar.sizeBytes.coerceAtLeast(1L)
            val mojangLibs = parsedVersion.libraries
            val mojangLibsBytesTotal = mojangLibs.sumOf { it.sizeBytes.coerceAtLeast(16_384L) }
            val fabricLibs = parsedFabric?.libraries.orEmpty()
            val fabricLibsBytesTotal = fabricProfileBytes + fabricLibs.sumOf { it.sizeBytes.coerceAtLeast(16_384L) }
            val assetsBytesTotal = assetObjects.sumOf { it.sizeBytes.coerceAtLeast(1_024L) }

            totalBytesPlanned = versionJsonBytes +
                assetIndexBytes +
                clientBytesTotal +
                mojangLibsBytesTotal +
                fabricLibsBytesTotal +
                assetsBytesTotal

            downloadedBytesAtomic.set(versionJsonBytes + assetIndexBytes + fabricProfileBytes)

            stages[clientJarIdx] = DownloadFileItem(
                fileName = parsedVersion.clientJar.relativePath,
                sizeMb = bytesToMb(clientBytesTotal),
                progress = 0f,
                status = DownloadStageStatus.WAITING,
            )
            stages[librariesIdx] = DownloadFileItem(
                fileName = "libraries/ (${mojangLibs.size} files)",
                sizeMb = bytesToMb(mojangLibsBytesTotal),
                progress = 0f,
                status = DownloadStageStatus.WAITING,
            )
            if (assetsObjectsIdx >= 0) {
                stages[assetsObjectsIdx] = DownloadFileItem(
                    fileName = "assets/objects/ (${assetObjects.size} files)",
                    sizeMb = bytesToMb(assetsBytesTotal),
                    progress = 0f,
                    status = DownloadStageStatus.WAITING,
                )
            }
            if (fabricIdx >= 0) {
                stages[fabricIdx] = DownloadFileItem(
                    fileName = "Fabric $loaderVersion (${fabricLibs.size} libs)",
                    sizeMb = bytesToMb(fabricLibsBytesTotal),
                    progress = 0f,
                    status = DownloadStageStatus.WAITING,
                )
            }
            emitSnapshot(parsedVersion.clientJar.relativePath, force = true)

            // 6. Download client JAR with live streaming progress + SHA-1 check
            stages[clientJarIdx] = stages[clientJarIdx].copy(status = DownloadStageStatus.DOWNLOADING)
            val clientTarget = File(rootDir, parsedVersion.clientJar.relativePath)
            var clientDownloaded = 0L
            downloadArtifactWithRetry(
                artifact = parsedVersion.clientJar,
                targetFile = clientTarget,
                onBytesDelta = { delta ->
                    clientDownloaded += delta
                    downloadedBytesAtomic.addAndGet(delta)
                    val stageProg = (clientDownloaded.toDouble() / clientBytesTotal.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                    stages[clientJarIdx] = stages[clientJarIdx].copy(
                        progress = stageProg,
                        status = DownloadStageStatus.DOWNLOADING,
                    )
                    emitSnapshot(parsedVersion.clientJar.relativePath)
                },
            )
            stages[clientJarIdx] = stages[clientJarIdx].copy(
                progress = 1f,
                status = DownloadStageStatus.DONE,
            )
            emitSnapshot(parsedVersion.clientJar.relativePath, force = true)

            // 7. Download Fabric libraries concurrently (if Fabric)
            if (fabricIdx >= 0 && parsedFabric != null) {
                stages[fabricIdx] = stages[fabricIdx].copy(status = DownloadStageStatus.DOWNLOADING)
                val fabricCompletedBytes = AtomicLong(fabricProfileBytes)
                downloadBatchConcurrently(
                    artifacts = fabricLibs,
                    concurrency = 8,
                    onFileProgress = { artifact, delta ->
                        val done = fabricCompletedBytes.addAndGet(delta)
                        downloadedBytesAtomic.addAndGet(delta)
                        val stageProg = (done.toDouble() / fabricLibsBytesTotal.coerceAtLeast(1L).toDouble())
                            .toFloat()
                            .coerceIn(0f, 1f)
                        stages[fabricIdx] = stages[fabricIdx].copy(
                            progress = stageProg,
                            status = DownloadStageStatus.DOWNLOADING,
                        )
                        emitSnapshot(artifact.displayName)
                    },
                )
                stages[fabricIdx] = stages[fabricIdx].copy(
                    progress = 1f,
                    status = DownloadStageStatus.DONE,
                )
                emitSnapshot(stages[fabricIdx].fileName, force = true)
            }

            // 8. Download Mojang libraries concurrently
            stages[librariesIdx] = stages[librariesIdx].copy(status = DownloadStageStatus.DOWNLOADING)
            val libsCompletedBytes = AtomicLong(0L)
            downloadBatchConcurrently(
                artifacts = mojangLibs,
                concurrency = 8,
                onFileProgress = { artifact, delta ->
                    val done = libsCompletedBytes.addAndGet(delta)
                    downloadedBytesAtomic.addAndGet(delta)
                    val stageProg = (done.toDouble() / mojangLibsBytesTotal.coerceAtLeast(1L).toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                    stages[librariesIdx] = stages[librariesIdx].copy(
                        progress = stageProg,
                        status = DownloadStageStatus.DOWNLOADING,
                    )
                    emitSnapshot(artifact.displayName)
                },
            )
            stages[librariesIdx] = stages[librariesIdx].copy(
                progress = 1f,
                status = DownloadStageStatus.DONE,
            )
            emitSnapshot(stages[librariesIdx].fileName, force = true)

            // 9. Download asset objects concurrently (32 workers, throttled UI callbacks)
            if (includeAssets && assetsObjectsIdx >= 0) {
                stages[assetsObjectsIdx] = stages[assetsObjectsIdx].copy(status = DownloadStageStatus.DOWNLOADING)
                val assetsCompletedBytes = AtomicLong(0L)
                downloadBatchConcurrently(
                    artifacts = assetObjects,
                    concurrency = 32,
                    onFileProgress = { artifact, delta ->
                        val done = assetsCompletedBytes.addAndGet(delta)
                        downloadedBytesAtomic.addAndGet(delta)
                        val stageProg = (done.toDouble() / assetsBytesTotal.coerceAtLeast(1L).toDouble())
                            .toFloat()
                            .coerceIn(0f, 1f)
                        stages[assetsObjectsIdx] = stages[assetsObjectsIdx].copy(
                            progress = stageProg,
                            status = DownloadStageStatus.DOWNLOADING,
                        )
                        emitSnapshot(artifact.displayName)
                    },
                )
                stages[assetsObjectsIdx] = stages[assetsObjectsIdx].copy(
                    progress = 1f,
                    status = DownloadStageStatus.DONE,
                )
            }

            // 10. Persist LauncherInstance to disk
            val mainClass = parsedFabric?.mainClass ?: parsedVersion.mainClass
            val instance = LauncherInstance(
                id = taskId,
                name = instanceName,
                mcVersion = mcVersion,
                loaderType = loaderType,
                loaderVersion = loaderVersion,
                createdAt = System.currentTimeMillis(),
                versionJsonPath = versionJsonRelPath,
                clientJarPath = parsedVersion.clientJar.relativePath,
                assetIndexId = parsedVersion.assetIndex.id,
                mainClass = mainClass,
            )
            saveInstance(instance)
            emitSnapshot(instanceName, force = true, isComplete = true)
            instance
        }

        result.onFailure { err ->
            if (err is CancellationException) throw err
            val currentIdx = stages.indexOfFirst { it.status == DownloadStageStatus.DOWNLOADING }
            if (currentIdx >= 0) {
                stages[currentIdx] = stages[currentIdx].copy(status = DownloadStageStatus.ERROR)
            }
            emitSnapshot(
                currentFile = err.message ?: "Download failed",
                force = true,
                isComplete = false,
                errorMsg = err.message ?: "Download failed",
            )
        }

        result
    }

    private suspend fun <T> runWorkerPool(
        items: List<T>,
        maxConcurrency: Int,
        action: suspend (item: T, workerDigest: MessageDigest, workerBuffer: ByteArray) -> Unit,
    ) = coroutineScope {
        if (items.isEmpty()) return@coroutineScope
        val workerCount = items.size.coerceAtMost(maxConcurrency).coerceAtLeast(1)
        val nextIndex = AtomicInteger(0)
        repeat(workerCount) {
            launch(Dispatchers.IO) {
                val workerDigest = MessageDigest.getInstance("SHA-1")
                val workerBuffer = ByteArray(16 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val index = nextIndex.getAndIncrement()
                    if (index >= items.size) break
                    action(items[index], workerDigest, workerBuffer)
                }
            }
        }
    }

    private suspend fun downloadBatchConcurrently(
        artifacts: List<DownloadArtifact>,
        concurrency: Int,
        onFileProgress: (artifact: DownloadArtifact, deltaBytes: Long) -> Unit,
    ) {
        runWorkerPool(artifacts, maxConcurrency = concurrency) { artifact, workerDigest, workerBuffer ->
            val targetFile = File(rootDir, artifact.relativePath)
            downloadArtifactWithRetry(
                artifact = artifact,
                targetFile = targetFile,
                reusableDigest = workerDigest,
                reusableBuffer = workerBuffer,
                onBytesDelta = { delta -> onFileProgress(artifact, delta) },
            )
        }
    }

    private suspend fun downloadArtifactWithRetry(
        artifact: DownloadArtifact,
        targetFile: File,
        skipInitialCacheCheck: Boolean = false,
        reusableDigest: MessageDigest? = null,
        reusableBuffer: ByteArray? = null,
        onBytesDelta: (Long) -> Unit,
    ) {
        // Skip already-valid files on disk
        if (!skipInitialCacheCheck &&
            isValidCachedFile(
                file = targetFile,
                expectedSha1 = artifact.sha1,
                expectedSize = artifact.sizeBytes,
                reusableDigest = reusableDigest,
                reusableBuffer = reusableBuffer,
            )
        ) {
            val existingSize = targetFile.length().coerceAtLeast(artifact.sizeBytes)
            if (existingSize > 0L) onBytesDelta(existingSize)
            return
        }

        var lastError: Throwable? = null
        for (attempt in 1..3) {
            var attemptBytesReported = 0L
            try {
                val downloaded = streamDownloadToFile(
                    urlString = artifact.url,
                    targetFile = targetFile,
                    expectedSha1 = artifact.sha1,
                    reusableDigest = reusableDigest,
                    reusableBuffer = reusableBuffer,
                    onBytesDelta = { delta ->
                        attemptBytesReported += delta
                        onBytesDelta(delta)
                    },
                )
                if (downloaded == 0L && artifact.sizeBytes > 0L) {
                    onBytesDelta(artifact.sizeBytes)
                }
                return
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                lastError = t
                if (attemptBytesReported > 0L) {
                    onBytesDelta(-attemptBytesReported)
                }
                if (attempt < 3) {
                    delay(250L * attempt)
                }
            }
        }
        throw lastError ?: IllegalStateException("Failed to download ${artifact.url}")
    }

    private suspend fun ensureJsonFile(
        targetFile: File,
        url: String,
        expectedSha1: String?,
        onDownloadDelta: (Long) -> Unit = {},
    ): Long {
        currentCoroutineContext().ensureActive()
        if (isValidCachedFile(targetFile, expectedSha1, expectedSize = 0L)) {
            return targetFile.length()
        }
        return streamDownloadToFile(
            urlString = url,
            targetFile = targetFile,
            expectedSha1 = expectedSha1,
            onBytesDelta = onDownloadDelta,
        )
    }

    private fun isValidCachedFile(
        file: File,
        expectedSha1: String?,
        expectedSize: Long,
        reusableDigest: MessageDigest? = null,
        reusableBuffer: ByteArray? = null,
    ): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val isJar = file.name.endsWith(".jar")
        val parent = if (isJar) file.parentFile else null
        val knownMarker = if (parent != null) File(parent, "${file.name}.${DOMREI_PATCH_MARKER_PREFIX}v12") else null

        var computedSha1: String? = null
        fun sha1(): String {
            return computedSha1 ?: computeSha1(file, reusableDigest, reusableBuffer).also { computedSha1 = it }
        }

        if (knownMarker != null && knownMarker.isFile) {
            val expectedContent = "${DOMREI_PATCH_MARKER_PREFIX}v12:${sha1()}"
            if (runCatching { knownMarker.readText().trim().equals(expectedContent, ignoreCase = true) }.getOrDefault(false)) {
                return true
            }
        }

        val sizeMatches = expectedSize <= 0L || file.length() == expectedSize
        if (sizeMatches) {
            if (expectedSha1.isNullOrBlank()) return true
            if (sha1().equals(expectedSha1, ignoreCase = true)) return true
        }

        return if (isJar) hasValidDomreiPatchMarker(file, sha1()) else false
    }

    /**
     * Compatibility-patched libraries (such as `oshi-core`, `text2speech`, and `authlib`) carry a
     * Domrei patch marker `<jar>.domrei_patch_vN` whose contents store `<markerSuffix>:<patchedSha1>`.
     * Accepting that verified patched SHA-1 prevents instance verification from overwriting Android
     * compatibility patches with unpatched Mojang JARs while leaving stale markers behind.
     */
    private fun hasValidDomreiPatchMarker(file: File, actualSha1: String): Boolean {
        val parent = file.parentFile ?: return false
        val markerPrefix = "${file.name}.$DOMREI_PATCH_MARKER_PREFIX"
        val markers = parent.listFiles { _, name -> name.startsWith(markerPrefix) }
            ?.takeIf { it.isNotEmpty() }
            ?: return false
        return markers.any { marker ->
            val markerSuffix = marker.name.removePrefix("${file.name}.")
            val expectedContent = "$markerSuffix:$actualSha1"
            runCatching { marker.readText().trim().equals(expectedContent, ignoreCase = true) }
                .getOrDefault(false)
        }
    }

    private fun clearDomreiPatchMarkers(file: File) {
        val parent = file.parentFile ?: return
        val markerPrefix = "${file.name}.$DOMREI_PATCH_MARKER_PREFIX"
        parent.listFiles { _, name -> name.startsWith(markerPrefix) }
            ?.forEach { it.delete() }
    }

    private suspend fun streamDownloadToFile(
        urlString: String,
        targetFile: File,
        expectedSha1: String?,
        reusableDigest: MessageDigest? = null,
        reusableBuffer: ByteArray? = null,
        onBytesDelta: (Long) -> Unit,
    ): Long {
        currentCoroutineContext().ensureActive()
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()

        val tempFile = File(parent, "${targetFile.name}.${java.util.UUID.randomUUID()}.tmp")
        if (tempFile.exists()) tempFile.delete()

        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DomreiLauncher/1.0")
        }

        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                error("HTTP $code downloading $urlString")
            }

            val digest = if (!expectedSha1.isNullOrBlank()) {
                (reusableDigest ?: MessageDigest.getInstance("SHA-1")).apply { reset() }
            } else {
                null
            }
            var totalRead = 0L
            val buffer = reusableBuffer ?: ByteArray(16 * 1024)

            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest?.update(buffer, 0, read)
                        totalRead += read
                        onBytesDelta(read.toLong())
                    }
                    output.flush()
                }
            }

            if (digest != null && !expectedSha1.isNullOrBlank()) {
                val actualSha1 = digestToHex(digest.digest())
                if (!actualSha1.equals(expectedSha1, ignoreCase = true)) {
                    tempFile.delete()
                    error("SHA-1 mismatch for ${targetFile.name}: expected $expectedSha1, got $actualSha1")
                }
            }

            replaceFileFromTemp(tempFile, targetFile)
            clearDomreiPatchMarkers(targetFile)
            return totalRead
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun replaceFileFromTemp(tempFile: File, targetFile: File) {
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    private fun writeTextAtomic(targetFile: File, text: String) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val temp = File(parent, "${targetFile.name}.tmp")
        temp.writeText(text, Charsets.UTF_8)
        replaceFileFromTemp(temp, targetFile)
    }

    companion object {
        private const val DOMREI_PATCH_MARKER_PREFIX = "domrei_patch_"
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        private fun digestToHex(bytes: ByteArray): String {
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[v ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(chars)
        }

        /**
         * Where instances, worlds and crash reports live: `Android/data/<pkg>/files/instances`,
         * directly under the app's external files directory. There is no extra `minecraft` wrapper:
         * the pinned Minecraft files Horizon imports live in the app's private storage instead.
         */
        fun resolveDefaultRootDir(context: Context): File {
            val externalDir = context.getExternalFilesDir(null)
            val targetDir = externalDir ?: context.filesDir

            // Earlier builds wrapped instances in `<external files>/minecraft/instances`. Move that
            // folder up to `<external files>/instances` once and drop the wrapper: `versions/`,
            // `libraries/` and `assets/` it also held belonged to the removed Java path, while the
            // game files Horizon imports now live in `data/data`.
            if (externalDir != null) {
                val previousRoot = File(externalDir, "minecraft")
                val previousInstances = File(previousRoot, "instances")
                if (previousInstances.isDirectory) {
                    val instances = File(targetDir, "instances")
                    runCatching {
                        instances.mkdirs()
                        previousInstances.listFiles()?.forEach { entry ->
                            val destination = File(instances, entry.name)
                            if (!destination.exists()) {
                                if (!entry.renameTo(destination)) {
                                    entry.copyRecursively(destination, overwrite = false)
                                    entry.deleteRecursively()
                                }
                            }
                        }
                        // Only drop the wrapper once no instance is left in it, so a conflicting
                        // entry never discards data (a repeated move then still works).
                        if (previousInstances.listFiles().isNullOrEmpty()) {
                            previousRoot.deleteRecursively()
                        }
                    }
                }
            }

            // Even older builds kept instances in the app's internal storage. Copy just that
            // subfolder: `<internal files>/minecraft` now holds Horizon's game files and must stay.
            val legacyInstances = File(context.filesDir, "minecraft/instances")
            if (legacyInstances.isDirectory) {
                val instances = File(targetDir, "instances")
                if (!instances.exists() && !legacyInstances.listFiles().isNullOrEmpty()) {
                    runCatching { legacyInstances.copyRecursively(instances, overwrite = false) }
                }
            }
            return targetDir
        }

        fun computeSha1(
            file: File,
            reusableDigest: MessageDigest? = null,
            reusableBuffer: ByteArray? = null,
        ): String {
            val digest = (reusableDigest ?: MessageDigest.getInstance("SHA-1")).apply { reset() }
            val buffer = reusableBuffer ?: ByteArray(16 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digestToHex(digest.digest())
        }

        private fun bytesToMb(bytes: Long): Float =
            (bytes / (1024f * 1024f)).coerceAtLeast(0.01f)
    }
}
