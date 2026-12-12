package com.domrei.gameengine.renderer

import android.content.Context
import com.domrei.gameengine.runtime.DomreiJliRunner
import com.domrei.gameengine.runtime.RuntimeAbi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Metadata for an imported custom Vulkan driver (`driver.zip`, e.g. Adrenotools Turnip).
 */
data class VulkanDriverInfo(
    val id: String,
    val displayName: String,
    val libraryName: String,
    val libDir: File,
    val primaryLibFile: File,
    val icdFile: File,
    val driverVersion: String? = null,
    val author: String? = null,
    val description: String? = null,
    val sourceFileName: String? = null,
)

/**
 * Unified selector item for the Vulkan Driver dropdown (either built-in default or an imported zip).
 */
data class VulkanDriverDescriptor(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val isDefault: Boolean,
    val driverInfo: VulkanDriverInfo? = null,
) {
    companion object {
        fun defaultOption(): VulkanDriverDescriptor = VulkanDriverDescriptor(
            id = VulkanDriverManager.DEFAULT_DRIVER_ID,
            displayName = "Default (Bundled Turnip)",
            subtitle = "Use the renderer's built-in Turnip Vulkan driver",
            isDefault = true,
            driverInfo = null,
        )

        fun fromDriver(info: VulkanDriverInfo): VulkanDriverDescriptor {
            val detailParts = buildList {
                info.driverVersion?.takeIf { it.isNotBlank() }?.let { add(it) }
                info.author?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (isEmpty()) {
                    add(info.libraryName)
                }
            }
            return VulkanDriverDescriptor(
                id = info.id,
                displayName = info.displayName,
                subtitle = detailParts.joinToString(" • "),
                isDefault = false,
                driverInfo = info,
            )
        }
    }
}

/**
 * Manages importing, persisting, selecting, and removing custom Vulkan `driver.zip` packages
 * (Adrenotools `meta.json` + `.so` bundles as well as plain `.so` zip archives).
 */
class VulkanDriverManager(
    val externalDriversDir: File,
    private val internalExecDriversDir: File = externalDriversDir,
) {
    constructor(context: Context) : this(
        externalDriversDir = File(context.filesDir, "vulkan_drivers"),
        internalExecDriversDir = File(context.filesDir, "vulkan_drivers"),
    )

    private fun preferenceFile(scope: String): File = File(
        externalDriversDir,
        if (scope == SCOPE_HORIZON) "selected_horizon_vulkan_driver.txt"
        else "selected_vulkan_driver.txt",
    )

    fun getAvailableDrivers(): List<VulkanDriverDescriptor> {
        val list = mutableListOf(VulkanDriverDescriptor.defaultOption())
        val installed = getImportedDrivers()
        for (driver in installed) {
            list += VulkanDriverDescriptor.fromDriver(driver)
        }
        return list
    }

    fun getImportedDrivers(): List<VulkanDriverInfo> {
        if (!externalDriversDir.isDirectory) return emptyList()
        val result = mutableListOf<VulkanDriverInfo>()
        externalDriversDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?.forEach { metaDir ->
                val metaFile = File(metaDir, DRIVER_META_FILE)
                if (!metaFile.isFile) return@forEach
                runCatching {
                    val json = JSONObject(metaFile.readText())
                    val id = json.optString("id").ifBlank { metaDir.name }
                    val displayName = json.optString("displayName").ifBlank { id }
                    val libraryName = json.optString("libraryName").ifBlank { "libvulkan_custom.so" }
                    val execDirPath = json.optString("execDir").takeIf { it.isNotBlank() }
                    val libDir = execDirPath?.let(::File)?.takeIf { it.isDirectory }
                        ?: File(internalExecDriversDir, id)
                    val primaryLib = File(libDir, libraryName)
                    if (!primaryLib.isFile || primaryLib.length() == 0L) return@runCatching
                    val icdFile = File(libDir, ICD_FILE_NAME)
                    if (!icdFile.isFile) {
                        writeIcdManifest(icdFile, primaryLib)
                    }
                    result += VulkanDriverInfo(
                        id = id,
                        displayName = displayName,
                        libraryName = libraryName,
                        libDir = libDir,
                        primaryLibFile = primaryLib,
                        icdFile = icdFile,
                        driverVersion = json.optString("driverVersion").takeIf { it.isNotBlank() },
                        author = json.optString("author").takeIf { it.isNotBlank() },
                        description = json.optString("description").takeIf { it.isNotBlank() },
                        sourceFileName = json.optString("sourceFileName").takeIf { it.isNotBlank() },
                    )
                }
            }
        return result.sortedBy { it.displayName.lowercase() }
    }

    fun getSelectedDriverDescriptor(scope: String = SCOPE_JAVA): VulkanDriverDescriptor {
        val preferenceFile = preferenceFile(scope)
        val savedId = runCatching {
            if (preferenceFile.isFile) preferenceFile.readText().trim() else null
        }.getOrNull()
        if (savedId.isNullOrBlank() || savedId == DEFAULT_DRIVER_ID) {
            return VulkanDriverDescriptor.defaultOption()
        }
        return getAvailableDrivers().firstOrNull { it.id == savedId }
            ?: VulkanDriverDescriptor.defaultOption()
    }

    fun getSelectedDriver(scope: String = SCOPE_JAVA): VulkanDriverInfo? =
        getSelectedDriverDescriptor(scope).driverInfo

    fun setSelectedDriver(id: String, scope: String = SCOPE_JAVA) {
        externalDriversDir.mkdirs()
        preferenceFile(scope).writeText(id.ifBlank { DEFAULT_DRIVER_ID })
    }

    suspend fun importDriverFromStream(
        inputStream: InputStream,
        originalName: String = "driver.zip",
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi(),
        scope: String = SCOPE_JAVA,
    ): Result<VulkanDriverInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val cacheDir = File(externalDriversDir, ".cache").apply { mkdirs() }
            val safeName = originalName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .ifBlank { "driver.zip" }
            val tempZip = File(cacheDir, "import_${System.currentTimeMillis()}_$safeName")
            try {
                FileOutputStream(tempZip).use { output ->
                    inputStream.copyTo(output, bufferSize = 32 * 1024)
                }
                importDriverZip(tempZip, originalName, abi).getOrThrow()
            } finally {
                tempZip.delete()
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    fun importDriverZip(
        archiveFile: File,
        originalName: String = archiveFile.name,
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi(),
        scope: String = SCOPE_JAVA,
    ): Result<VulkanDriverInfo> {
        return runCatching {
            if (!archiveFile.isFile || archiveFile.length() == 0L) {
                throw IOException("Selected driver archive is empty or missing")
            }

            var metaJsonText: String? = null
            val soEntries = mutableListOf<String>()

            ZipFile(archiveFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/')
                    if (name.contains("..")) continue
                    val fileName = name.substringAfterLast('/')
                    if (fileName.equals("meta.json", ignoreCase = true) && metaJsonText == null) {
                        metaJsonText = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                    } else if (fileName.endsWith(".so", ignoreCase = true)) {
                        soEntries += name
                    }
                }

                if (soEntries.isEmpty()) {
                    throw IOException("No Vulkan .so driver library found inside $originalName")
                }

                val metaJson = metaJsonText?.let { runCatching { JSONObject(it) }.getOrNull() }
                val fallbackBaseName = originalName
                    .removeSuffix(".zip")
                    .removeSuffix(".ZIP")
                    .ifBlank { "Custom Vulkan Driver" }
                val displayName = metaJson?.optString("name")?.takeIf { it.isNotBlank() }
                    ?: fallbackBaseName
                val driverVersion = metaJson?.optString("driverVersion")?.takeIf { it.isNotBlank() }
                val author = metaJson?.optString("author")?.takeIf { it.isNotBlank() }
                val description = metaJson?.optString("description")?.takeIf { it.isNotBlank() }
                val declaredLibName = metaJson?.optString("libraryName")?.takeIf { it.isNotBlank() }

                val driverId = buildUniqueDriverId(displayName)
                val metaDir = File(externalDriversDir, driverId).apply { mkdirs() }
                val execDir = File(internalExecDriversDir, driverId).apply { mkdirs() }

                val abiFilteredEntries = filterEntriesForAbi(soEntries, abi)
                val extractedFiles = mutableListOf<File>()
                val canonicalExecDir = execDir.canonicalFile

                for (entryPath in abiFilteredEntries) {
                    val entry = zip.getEntry(entryPath) ?: continue
                    val outName = entryPath.substringAfterLast('/')
                    val outFile = File(execDir, outName)
                    if (!outFile.canonicalFile.path.startsWith(canonicalExecDir.path + File.separator)) {
                        throw IOException("Unsafe archive entry path: $entryPath")
                    }
                    if (outFile.exists()) {
                        outFile.setWritable(true, true)
                    }
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(outFile).use { output ->
                            input.copyTo(output, bufferSize = 32 * 1024)
                        }
                    }
                    extractedFiles += outFile
                }

                if (extractedFiles.isEmpty()) {
                    throw IOException("Failed to extract Vulkan driver libraries for ${abi.androidAbi}")
                }

                val primaryLib = selectPrimaryLibrary(extractedFiles, declaredLibName)
                val icdFile = File(execDir, ICD_FILE_NAME)
                writeIcdManifest(icdFile, primaryLib)

                DomreiJliRunner.enforceReadOnlyExecutablePermissions(execDir)

                val persistedMeta = JSONObject().apply {
                    put("id", driverId)
                    put("displayName", displayName)
                    put("libraryName", primaryLib.name)
                    put("execDir", execDir.absolutePath)
                    put("driverVersion", driverVersion ?: "")
                    put("author", author ?: "")
                    put("description", description ?: "")
                    put("sourceFileName", originalName)
                }
                File(metaDir, DRIVER_META_FILE).writeText(persistedMeta.toString(2))

                setSelectedDriver(driverId, scope)

                VulkanDriverInfo(
                    id = driverId,
                    displayName = displayName,
                    libraryName = primaryLib.name,
                    libDir = execDir,
                    primaryLibFile = primaryLib,
                    icdFile = icdFile,
                    driverVersion = driverVersion,
                    author = author,
                    description = description,
                    sourceFileName = originalName,
                )
            }
        }
    }

    fun deleteDriver(driverId: String): Boolean {
        if (driverId.isBlank() || driverId == DEFAULT_DRIVER_ID) return false
        val metaDir = File(externalDriversDir, driverId)
        val execDir = File(internalExecDriversDir, driverId)
        DomreiJliRunner.restoreWritablePermissions(execDir)
        val deletedMeta = if (metaDir.exists()) metaDir.deleteRecursively() else false
        val deletedExec = if (execDir.exists() && execDir.absolutePath != metaDir.absolutePath) {
            execDir.deleteRecursively()
        } else {
            deletedMeta
        }
        if (getSelectedDriverDescriptor(SCOPE_JAVA).id == driverId) {
            setSelectedDriver(DEFAULT_DRIVER_ID, SCOPE_JAVA)
        }
        if (getSelectedDriverDescriptor(SCOPE_HORIZON).id == driverId) {
            setSelectedDriver(DEFAULT_DRIVER_ID, SCOPE_HORIZON)
        }
        return deletedMeta || deletedExec
    }

    private fun filterEntriesForAbi(entries: List<String>, abi: RuntimeAbi): List<String> {
        val abiTokens = when (abi) {
            RuntimeAbi.ARM64 -> listOf("arm64-v8a", "arm64", "aarch64")
            RuntimeAbi.ARM32 -> listOf("armeabi-v7a", "armeabi", "arm")
            RuntimeAbi.X86_64 -> listOf("x86_64", "amd64")
            RuntimeAbi.X86 -> listOf("x86", "i386")
        }
        val matchingAbi = entries.filter { path ->
            val parentSegments = path.substringBeforeLast('/', "").split('/').map { it.lowercase() }
            abiTokens.any { token -> token in parentSegments }
        }
        if (matchingAbi.isNotEmpty()) return matchingAbi

        val rootLevel = entries.filter { !it.contains('/') }
        return rootLevel.ifEmpty { entries }
    }

    private fun selectPrimaryLibrary(files: List<File>, declaredLibName: String?): File {
        if (!declaredLibName.isNullOrBlank()) {
            val cleanName = declaredLibName.substringAfterLast('/')
            files.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }?.let { return it }
        }
        return files.firstOrNull { it.name.startsWith("vulkan.", ignoreCase = true) }
            ?: files.firstOrNull { it.name.contains("vulkan", ignoreCase = true) }
            ?: files.first()
    }

    private fun buildUniqueDriverId(displayName: String): String {
        val slug = displayName.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "custom_vulkan" }
            .take(40)
        var candidate = slug
        var suffix = 2
        while (File(externalDriversDir, candidate).exists() ||
            File(internalExecDriversDir, candidate).exists()
        ) {
            candidate = "${slug}_$suffix"
            suffix++
        }
        return candidate
    }

    private fun writeIcdManifest(icdFile: File, libraryFile: File) {
        val json = JSONObject().apply {
            put("file_format_version", "1.0.0")
            put(
                "ICD",
                JSONObject().apply {
                    put("library_path", libraryFile.absolutePath)
                    put("api_version", "1.3.0")
                },
            )
        }
        if (icdFile.exists()) {
            icdFile.setWritable(true, true)
        }
        icdFile.writeText(json.toString(2))
    }

    companion object {
        const val DEFAULT_DRIVER_ID = "default"
        const val SCOPE_JAVA = "java"
        const val SCOPE_HORIZON = "horizon"
        private const val DRIVER_META_FILE = "driver_meta.json"
        private const val ICD_FILE_NAME = "icd.json"
    }
}
