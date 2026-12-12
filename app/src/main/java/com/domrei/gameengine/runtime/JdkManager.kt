package com.domrei.gameengine.runtime

import android.content.Context
import android.os.Build
import android.system.Os
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * Supported OpenJDK runtime versions provided by ZalithLauncher2 for Android.
 */
enum class JavaRuntimeVersion(
    val major: Int,
    val dirName: String,
    val displayName: String,
    val supportedMinecraftRange: String
) {
    JRE_8(
        major = 8,
        dirName = "jre-8",
        displayName = "Internal 8",
        supportedMinecraftRange = "Minecraft ≤ 1.16.5"
    ),
    JRE_17(
        major = 17,
        dirName = "jre-17",
        displayName = "Internal 17",
        supportedMinecraftRange = "Minecraft 1.17 – 1.20.4"
    ),
    JRE_21(
        major = 21,
        dirName = "jre-21",
        displayName = "Internal 21",
        supportedMinecraftRange = "Minecraft 1.20.5 – 1.21.x"
    ),
    JRE_25(
        major = 25,
        dirName = "jre-25",
        displayName = "Internal 25",
        supportedMinecraftRange = "Minecraft 26.x+"
    );

    companion object {
        fun fromMajor(major: Int): JavaRuntimeVersion {
            return when {
                major >= 25 -> JRE_25
                major >= 21 -> JRE_21
                major >= 16 -> JRE_17
                else -> JRE_8
            }
        }

        fun fromDirName(dirName: String?): JavaRuntimeVersion? {
            val normalized = dirName?.trim() ?: return null
            return entries.firstOrNull { it.dirName.equals(normalized, ignoreCase = true) }
        }
    }
}

/**
 * Supported Android device ABIs and their corresponding ZalithLauncher2 archive suffixes.
 */
enum class RuntimeAbi(
    val androidAbi: String,
    val zalithArchiveSuffix: String,
    val jre8ArchDir: String
) {
    ARM64(
        androidAbi = "arm64-v8a",
        zalithArchiveSuffix = "arm64",
        jre8ArchDir = "aarch64"
    ),
    ARM32(
        androidAbi = "armeabi-v7a",
        zalithArchiveSuffix = "arm",
        jre8ArchDir = "arm"
    ),
    X86_64(
        androidAbi = "x86_64",
        zalithArchiveSuffix = "x86_64",
        jre8ArchDir = "amd64"
    ),
    X86(
        androidAbi = "x86",
        zalithArchiveSuffix = "x86",
        jre8ArchDir = "i386"
    );

    val binArchiveFileName: String
        get() = "bin-$zalithArchiveSuffix.tar.xz"

    companion object {
        fun fromAndroidAbi(abi: String): RuntimeAbi? {
            return entries.firstOrNull { it.androidAbi.equals(abi, ignoreCase = true) }
        }

        fun detectDeviceAbi(): RuntimeAbi {
            val supportedAbis = try {
                Build.SUPPORTED_ABIS?.toList().orEmpty()
            } catch (_: Throwable) {
                emptyList()
            }
            for (abi in supportedAbis) {
                fromAndroidAbi(abi)?.let { return it }
            }
            return ARM64
        }
    }
}

data class RuntimeDownloadProgress(
    val runtimeVersion: JavaRuntimeVersion,
    val stage: String,
    val progressFraction: Float,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 0f,
    val speedMbPerSec: Float = 0f,
)

data class InstalledJavaRuntime(
    val version: JavaRuntimeVersion,
    val abi: RuntimeAbi,
    val homeDir: File,
    val execHomeDir: File,
    val javaExecutable: File,
    val libJliSo: File?,
    val libJvmSo: File?,
    val libraryDirs: List<File>,
    val releaseVersionTag: String
)

/**
 * Clean-room OpenJDK Runtime Manager that downloads, extracts, and verifies
 * Android OpenJDK builds (JRE 8, 17, 21, 25) from ZalithLauncher2's repository
 * directly into `/data/data/com.domrei.launcher/files/runtimes/` for maximum speed.
 */
class JdkManager(
    val externalRootDir: File,
    private val internalExecRootDir: File = externalRootDir,
    private val nativeLibraryDir: File? = null
) {
    constructor(context: Context) : this(
        externalRootDir = File(context.filesDir, "runtimes"),
        internalExecRootDir = File(context.filesDir, "runtimes"),
        nativeLibraryDir = context.applicationInfo.nativeLibraryDir?.let { File(it) }
    )

    val runtimesDir: File
        get() = externalRootDir

    fun getRuntimeStorageDir(version: JavaRuntimeVersion): File {
        return File(externalRootDir, version.dirName)
    }

    fun getRuntimeExecDir(version: JavaRuntimeVersion): File {
        return File(internalExecRootDir, version.dirName)
    }

    fun buildUniversalArchiveUrl(version: JavaRuntimeVersion): String {
        return "$DOMREI_RUNTIMES_BASE_URL/${version.dirName}/$UNIVERSAL_ARCHIVE_NAME"
    }

    fun buildBinArchiveUrl(version: JavaRuntimeVersion, abi: RuntimeAbi): String {
        val resolvedAbi = if (version == JavaRuntimeVersion.JRE_25 && abi == RuntimeAbi.X86) {
            RuntimeAbi.X86_64
        } else {
            abi
        }
        return "$DOMREI_RUNTIMES_BASE_URL/${version.dirName}/${resolvedAbi.binArchiveFileName}"
    }

    fun buildVersionUrl(version: JavaRuntimeVersion): String {
        return "$DOMREI_RUNTIMES_BASE_URL/${version.dirName}/version"
    }

    /**
     * Checks whether the specified OpenJDK runtime is already extracted and valid on disk.
     */
    fun getInstalledRuntime(
        version: JavaRuntimeVersion,
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi()
    ): InstalledJavaRuntime? {
        val storageDir = getRuntimeStorageDir(version)
        val execDir = getRuntimeExecDir(version)
        val rawHome = when {
            File(execDir, "bin/java").isFile -> execDir
            File(storageDir, "bin/java").isFile -> storageDir
            else -> return null
        }
        val activeHome = runCatching { rawHome.canonicalFile }.getOrElse { rawHome.absoluteFile }
        val markerFile = File(activeHome, INSTALLED_MARKER_FILE).takeIf { it.isFile }
            ?: File(storageDir, INSTALLED_MARKER_FILE).takeIf { it.isFile }
            ?: return null

        val javaBin = File(activeHome, "bin/java")
        if (!javaBin.isFile) return null

        val libDirs = resolveLibraryDirectories(activeHome, abi)
        val libJvm = libDirs.map { File(it, "libjvm.so") }.firstOrNull { it.isFile }
        val libJli = libDirs.map { File(it, "libjli.so") }.firstOrNull { it.isFile }
        if (libJvm == null) return null

        // Skip expensive tree walks when binaries/libraries already have read+exec and are read-only.
        if (!javaBin.canExecute() || javaBin.canWrite() || !libJvm.canExecute() || libJvm.canWrite() ||
            (libJli != null && (!libJli.canExecute() || libJli.canWrite()))
        ) {
            applyExecutablePermissions(activeHome)
        }

        // Verify Java 8 runtime archives are unpacked from Pack200
        if (version == JavaRuntimeVersion.JRE_8) {
            val rtJar = File(activeHome, "lib/rt.jar")
            val jreRtJar = File(activeHome, "jre/lib/rt.jar")
            if (!rtJar.isFile && !jreRtJar.isFile) {
                val hasPack = activeHome.walkTopDown().any { it.isFile && it.name.endsWith(".pack") }
                if (hasPack) {
                    runCatching { unpackPack200Files(activeHome) }
                    if (!rtJar.isFile && !jreRtJar.isFile) {
                        return null
                    }
                }
            }
        }

        val versionTag = runCatching { markerFile.readText().trim() }.getOrDefault("1")
        return InstalledJavaRuntime(
            version = version,
            abi = abi,
            homeDir = activeHome,
            execHomeDir = activeHome,
            javaExecutable = javaBin,
            libJliSo = libJli,
            libJvmSo = libJvm,
            libraryDirs = libDirs,
            releaseVersionTag = versionTag
        )
    }

    fun listInstalledRuntimes(
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi()
    ): Map<JavaRuntimeVersion, InstalledJavaRuntime?> {
        return JavaRuntimeVersion.entries.associateWith { getInstalledRuntime(it, abi) }
    }

    /**
     * Ensures the specified OpenJDK version is downloaded into `/data/data/.../files/runtimes/`
     * and extracted for the target ABI.
     */
    suspend fun ensureRuntimeInstalled(
        version: JavaRuntimeVersion,
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi(),
        forceReinstall: Boolean = false,
        onProgress: (RuntimeDownloadProgress) -> Unit = {}
    ): Result<InstalledJavaRuntime> = withContext(Dispatchers.IO) {
        runCatching {
            if (!forceReinstall) {
                getInstalledRuntime(version, abi)?.let { existing ->
                    onProgress(
                        RuntimeDownloadProgress(
                            runtimeVersion = version,
                            stage = "${version.displayName} ready",
                            progressFraction = 1f
                        )
                    )
                    return@runCatching existing
                }
            }

            val storageDir = getRuntimeStorageDir(version)
            val execDir = getRuntimeExecDir(version)
            val cacheDir = File(externalRootDir, ".cache/${version.dirName}")
            cacheDir.mkdirs()

            if (forceReinstall) {
                runCatching { storageDir.setWritable(true, true) }
                storageDir.deleteRecursively()
                if (execDir.absolutePath != storageDir.absolutePath) {
                    runCatching { execDir.setWritable(true, true) }
                    execDir.deleteRecursively()
                }
            }
            storageDir.mkdirs()
            execDir.mkdirs()

            val universalArchive = File(cacheDir, UNIVERSAL_ARCHIVE_NAME)
            val binArchive = File(cacheDir, abi.binArchiveFileName)

            onProgress(
                RuntimeDownloadProgress(
                    runtimeVersion = version,
                    stage = "Downloading ${version.displayName} universal package...",
                    progressFraction = 0.03f
                )
            )
            downloadFileWithProgress(
                url = buildUniversalArchiveUrl(version),
                targetFile = universalArchive
            ) { fraction, downloadedMb, totalMb, speedMbPerSec ->
                onProgress(
                    RuntimeDownloadProgress(
                        runtimeVersion = version,
                        stage = "Downloading ${version.displayName} universal (${(fraction * 100).toInt()}%)",
                        progressFraction = 0.03f + fraction * 0.42f,
                        downloadedMb = downloadedMb,
                        totalMb = totalMb,
                        speedMbPerSec = speedMbPerSec
                    )
                )
            }

            coroutineContext.ensureActive()

            onProgress(
                RuntimeDownloadProgress(
                    runtimeVersion = version,
                    stage = "Downloading ${version.displayName} (${abi.androidAbi}) binaries...",
                    progressFraction = 0.45f
                )
            )
            downloadFileWithProgress(
                url = buildBinArchiveUrl(version, abi),
                targetFile = binArchive
            ) { fraction, downloadedMb, totalMb, speedMbPerSec ->
                onProgress(
                    RuntimeDownloadProgress(
                        runtimeVersion = version,
                        stage = "Downloading ${version.displayName} ${abi.androidAbi} (${(fraction * 100).toInt()}%)",
                        progressFraction = 0.45f + fraction * 0.25f,
                        downloadedMb = downloadedMb,
                        totalMb = totalMb,
                        speedMbPerSec = speedMbPerSec
                    )
                )
            }

            val remoteVersionTag = runCatching {
                downloadString(buildVersionUrl(version)).trim()
            }.getOrDefault("2")

            coroutineContext.ensureActive()

            onProgress(
                RuntimeDownloadProgress(
                    runtimeVersion = version,
                    stage = "Extracting ${version.displayName} universal files...",
                    progressFraction = 0.72f
                )
            )
            extractTarXzArchive(universalArchive, storageDir)

            onProgress(
                RuntimeDownloadProgress(
                    runtimeVersion = version,
                    stage = "Extracting ${version.displayName} (${abi.androidAbi}) binaries...",
                    progressFraction = 0.85f
                )
            )
            extractTarXzArchive(binArchive, storageDir)
            unpackPack200Files(storageDir)

            if (execDir.absolutePath != storageDir.absolutePath) {
                onProgress(
                    RuntimeDownloadProgress(
                        runtimeVersion = version,
                        stage = "Preparing ${version.displayName} executable runtime...",
                        progressFraction = 0.93f
                    )
                )
                extractTarXzArchive(universalArchive, execDir)
                extractTarXzArchive(binArchive, execDir)
                unpackPack200Files(execDir)
                applyExecutablePermissions(execDir)
            }
            applyExecutablePermissions(storageDir)

            universalArchive.delete()
            binArchive.delete()

            File(storageDir, INSTALLED_MARKER_FILE).writeText(remoteVersionTag)
            if (execDir.absolutePath != storageDir.absolutePath) {
                File(execDir, INSTALLED_MARKER_FILE).writeText(remoteVersionTag)
            }

            val installed = getInstalledRuntime(version, abi)
                ?: throw IOException("Failed to verify extracted ${version.displayName} in ${storageDir.absolutePath}")

            onProgress(
                RuntimeDownloadProgress(
                    runtimeVersion = version,
                    stage = "${version.displayName} installed",
                    progressFraction = 1f
                )
            )
            installed
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Removes the downloaded OpenJDK runtime directory and cached archives for [version].
     */
    fun deleteRuntime(version: JavaRuntimeVersion): Boolean {
        val storageDir = getRuntimeStorageDir(version)
        val execDir = getRuntimeExecDir(version)
        val cacheDir = File(externalRootDir, ".cache/${version.dirName}")
        var deleted = true
        listOf(storageDir, execDir, cacheDir).distinctBy { it.absolutePath }.forEach { dir ->
            if (dir.exists()) {
                runCatching { dir.setWritable(true, true) }
                if (!dir.deleteRecursively() && dir.exists()) {
                    deleted = false
                }
            }
        }
        return deleted
    }

    private enum class RuntimeArchiveFormat {
        TAR_XZ,
        TAR_GZ,
        TAR,
        ZIP
    }

    /**
     * Imports a user-supplied OpenJDK archive (`.tar.xz`, `.txz`, `.tar.gz`, `.tgz`, `.tar`, or `.zip`),
     * detects its Java major version from `release` metadata / layout, unpacks Pack200 jars if needed,
     * and installs it into the corresponding managed runtime slot.
     */
    suspend fun importRuntimeArchive(
        archiveFile: File,
        archiveNameHint: String? = archiveFile.name,
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi()
    ): Result<InstalledJavaRuntime> = withContext(Dispatchers.IO) {
        runCatching {
            if (!archiveFile.isFile) {
                throw IOException("Runtime archive does not exist: ${archiveFile.absolutePath}")
            }
            val stagingDir = File(externalRootDir, ".import_staging_${System.currentTimeMillis()}")
            try {
                extractRuntimeArchive(archiveFile, archiveNameHint, stagingDir)
                coroutineContext.ensureActive()

                val jreHome = findJreHomeDirectory(stagingDir)
                    ?: throw IOException("Invalid Internal archive: missing bin/java or libjvm.so")

                unpackPack200Files(jreHome)

                val (detectedVersion, detectedTag) = detectImportedRuntimeVersion(jreHome, archiveNameHint)
                val storageDir = getRuntimeStorageDir(detectedVersion)
                val execDir = getRuntimeExecDir(detectedVersion)

                deleteRuntime(detectedVersion)
                storageDir.parentFile?.mkdirs()

                if (!jreHome.renameTo(storageDir)) {
                    jreHome.copyRecursively(storageDir, overwrite = true)
                }
                if (execDir.absolutePath != storageDir.absolutePath) {
                    execDir.parentFile?.mkdirs()
                    storageDir.copyRecursively(execDir, overwrite = true)
                    applyExecutablePermissions(execDir)
                }
                applyExecutablePermissions(storageDir)

                val markerValue = "imported:${detectedTag ?: detectedVersion.dirName}"
                File(storageDir, INSTALLED_MARKER_FILE).writeText(markerValue)
                if (execDir.absolutePath != storageDir.absolutePath) {
                    File(execDir, INSTALLED_MARKER_FILE).writeText(markerValue)
                }

                getInstalledRuntime(detectedVersion, abi)
                    ?: throw IOException("Imported runtime is incompatible with ${abi.androidAbi} (missing libjvm.so)")
            } finally {
                runCatching { stagingDir.setWritable(true, true) }
                stagingDir.deleteRecursively()
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun extractRuntimeArchive(
        archiveFile: File,
        archiveNameHint: String?,
        destinationDir: File
    ) {
        when (detectArchiveFormat(archiveFile, archiveNameHint)) {
            RuntimeArchiveFormat.TAR_XZ -> extractTarXzArchive(archiveFile, destinationDir)
            RuntimeArchiveFormat.TAR_GZ -> FileInputStream(archiveFile).use { fis ->
                BufferedInputStream(fis, 64 * 1024).use { bis ->
                    GzipCompressorInputStream(bis).use { gzis ->
                        TarArchiveInputStream(gzis).use { tarIn ->
                            extractTarEntries(tarIn, destinationDir)
                        }
                    }
                }
            }
            RuntimeArchiveFormat.TAR -> FileInputStream(archiveFile).use { fis ->
                BufferedInputStream(fis, 64 * 1024).use { bis ->
                    TarArchiveInputStream(bis).use { tarIn ->
                        extractTarEntries(tarIn, destinationDir)
                    }
                }
            }
            RuntimeArchiveFormat.ZIP -> extractZipArchive(archiveFile, destinationDir)
        }
    }

    private fun detectArchiveFormat(archiveFile: File, archiveNameHint: String?): RuntimeArchiveFormat {
        val header = ByteArray(6)
        val count = FileInputStream(archiveFile).use { it.read(header) }
        if (count >= 6 &&
            header[0] == 0xFD.toByte() &&
            header[1] == 0x37.toByte() &&
            header[2] == 0x7A.toByte() &&
            header[3] == 0x58.toByte() &&
            header[4] == 0x5A.toByte() &&
            header[5] == 0x00.toByte()
        ) {
            return RuntimeArchiveFormat.TAR_XZ
        }
        if (count >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()) {
            return RuntimeArchiveFormat.TAR_GZ
        }
        if (count >= 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) {
            return RuntimeArchiveFormat.ZIP
        }
        val lower = (archiveNameHint ?: archiveFile.name).trim().lowercase()
        return when {
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> RuntimeArchiveFormat.TAR_XZ
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> RuntimeArchiveFormat.TAR_GZ
            lower.endsWith(".zip") -> RuntimeArchiveFormat.ZIP
            lower.endsWith(".tar") -> RuntimeArchiveFormat.TAR
            else -> throw IOException("Unsupported runtime archive format: ${archiveNameHint ?: archiveFile.name}")
        }
    }

    /**
     * Extracts a `.tar.xz` archive into `destinationDir`, preserving symbolic links and permissions.
     */
    fun extractTarXzArchive(archiveFile: File, destinationDir: File) {
        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis, 64 * 1024).use { bis ->
                XZInputStream(bis).use { xzis ->
                    TarArchiveInputStream(xzis).use { tarIn ->
                        extractTarEntries(tarIn, destinationDir)
                    }
                }
            }
        }
    }

    private fun extractTarEntries(tarIn: TarArchiveInputStream, destinationDir: File) {
        destinationDir.mkdirs()
        val canonicalDestPath = destinationDir.canonicalPath + File.separator
        val pendingSymlinks = mutableListOf<Pair<File, String>>()
        val buffer = ByteArray(32 * 1024)

        var entry = tarIn.nextEntry
        while (entry != null) {
            val cleanName = entry.name.removePrefix("./").removePrefix("/")
            if (cleanName.isNotEmpty()) {
                val outFile = resolveSafeArchiveTarget(destinationDir, canonicalDestPath, cleanName, entry.name)
                when {
                    entry.isDirectory -> outFile.mkdirs()
                    entry.isSymbolicLink -> pendingSymlinks += outFile to entry.linkName
                    else -> {
                        writeStreamToFile(tarIn, outFile, buffer)
                        if ((entry.mode and 0b001_001_001) != 0 || isExecutableRuntimeEntry(cleanName)) {
                            outFile.setExecutable(true, false)
                        }
                    }
                }
            }
            entry = tarIn.nextEntry
        }

        for ((linkFile, targetPath) in pendingSymlinks) {
            linkFile.parentFile?.mkdirs()
            createSymbolicLinkCompat(linkFile = linkFile, targetPath = targetPath).onFailure {
                val resolvedTarget = File(linkFile.parentFile, targetPath)
                if (resolvedTarget.isFile) {
                    resolvedTarget.copyTo(linkFile, overwrite = true)
                    linkFile.setExecutable(true, false)
                }
            }
        }
    }

    /**
     * Creates a POSIX symbolic link using Android's `Os.symlink` (API 21+) with reflective
     * `java.nio.file.Files` fallback for host JVM unit tests so Android Lint remains clean on API 24.
     */
    private fun createSymbolicLinkCompat(linkFile: File, targetPath: String): Result<Unit> = runCatching {
        val osSucceeded = runCatching {
            runCatching { Os.lstat(linkFile.absolutePath) }.onSuccess {
                Os.remove(linkFile.absolutePath)
            }
            Os.symlink(targetPath, linkFile.absolutePath)
            true
        }.getOrDefault(false)
        if (!osSucceeded) {
            val filesClass = Class.forName("java.nio.file.Files")
            val pathClass = Class.forName("java.nio.file.Path")
            val fileAttributeArrayClass = java.lang.reflect.Array.newInstance(
                Class.forName("java.nio.file.attribute.FileAttribute"),
                0,
            ).javaClass
            val linkPath = File::class.java.getMethod("toPath").invoke(linkFile)
            val targetPathObj = File::class.java.getMethod("toPath").invoke(File(targetPath))
            val isSymLink = filesClass.getMethod("isSymbolicLink", pathClass)
                .invoke(null, linkPath) as Boolean
            if (linkFile.exists() || isSymLink) {
                filesClass.getMethod("deleteIfExists", pathClass).invoke(null, linkPath)
            }
            val emptyAttrs = java.lang.reflect.Array.newInstance(
                Class.forName("java.nio.file.attribute.FileAttribute"),
                0,
            )
            filesClass.getMethod(
                "createSymbolicLink",
                pathClass,
                pathClass,
                fileAttributeArrayClass,
            ).invoke(null, linkPath, targetPathObj, emptyAttrs)
        }
    }

    private fun extractZipArchive(archiveFile: File, destinationDir: File) {
        destinationDir.mkdirs()
        val canonicalDestPath = destinationDir.canonicalPath + File.separator
        val buffer = ByteArray(32 * 1024)
        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis, 64 * 1024).use { bis ->
                ZipInputStream(bis).use { zipIn ->
                    var entry = zipIn.nextEntry
                    while (entry != null) {
                        val cleanName = entry.name.removePrefix("./").removePrefix("/")
                        if (cleanName.isNotEmpty()) {
                            val outFile = resolveSafeArchiveTarget(destinationDir, canonicalDestPath, cleanName, entry.name)
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                writeStreamToFile(zipIn, outFile, buffer)
                                if (isExecutableRuntimeEntry(cleanName)) {
                                    outFile.setExecutable(true, false)
                                }
                            }
                        }
                        zipIn.closeEntry()
                        entry = zipIn.nextEntry
                    }
                }
            }
        }
    }

    private fun resolveSafeArchiveTarget(
        destinationDir: File,
        canonicalDestPath: String,
        cleanName: String,
        rawName: String
    ): File {
        val outFile = File(destinationDir, cleanName)
        val canonicalOutPath = outFile.canonicalPath
        if (!canonicalOutPath.startsWith(canonicalDestPath) &&
            canonicalOutPath != destinationDir.canonicalPath
        ) {
            throw IOException("Blocked zip-slip entry: $rawName")
        }
        return outFile
    }

    private fun writeStreamToFile(input: InputStream, outFile: File, buffer: ByteArray) {
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) {
            outFile.setWritable(true, true)
            outFile.delete()
        }
        FileOutputStream(outFile).use { fos ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                fos.write(buffer, 0, read)
            }
        }
    }

    private fun isExecutableRuntimeEntry(cleanName: String): Boolean {
        return cleanName.startsWith("bin/") ||
            cleanName.contains("/bin/") ||
            cleanName.endsWith(".so") ||
            cleanName.endsWith("jexec") ||
            cleanName.endsWith("jspawnhelper")
    }

    private fun findJreHomeDirectory(stagingDir: File): File? {
        val queue = ArrayDeque<File>()
        queue.add(stagingDir)
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            if (File(dir, "bin/java").isFile && containsLibJvm(dir)) {
                return dir
            }
            dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { child ->
                queue.add(child)
            }
        }
        return null
    }

    private fun containsLibJvm(homeDir: File): Boolean {
        return listOf("lib", "jre/lib").any { rel ->
            val sub = File(homeDir, rel)
            sub.isDirectory && sub.walkTopDown().any { it.isFile && it.name == "libjvm.so" }
        }
    }

    private fun detectImportedRuntimeVersion(
        jreHome: File,
        archiveNameHint: String?
    ): Pair<JavaRuntimeVersion, String?> {
        val releaseFile = File(jreHome, "release").takeIf { it.isFile }
        if (releaseFile != null) {
            val javaVersionLine = runCatching {
                releaseFile.readLines().firstOrNull { it.trim().startsWith("JAVA_VERSION=") }
            }.getOrNull()
            val rawVer = javaVersionLine
                ?.substringAfter('=')
                ?.trim()
                ?.trim('"', '\'')
                ?.takeIf { it.isNotEmpty() }
            if (rawVer != null) {
                val major = parseJavaMajorVersion(rawVer)
                if (major != null) {
                    return JavaRuntimeVersion.fromMajor(major) to rawVer
                }
            }
        }

        if (File(jreHome, "lib/rt.jar").isFile ||
            File(jreHome, "jre/lib/rt.jar").isFile ||
            jreHome.walkTopDown().any { it.isFile && it.name == "rt.jar.pack" }
        ) {
            return JavaRuntimeVersion.JRE_8 to null
        }

        val hintMatch = archiveNameHint?.let {
            Regex("""(?:jre|jdk|openjdk|java)[-_. ]?(25|21|17|8)(?!\d)""", RegexOption.IGNORE_CASE).find(it)
        }
        val hintMajor = hintMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (hintMajor != null) {
            return JavaRuntimeVersion.fromMajor(hintMajor) to null
        }

        return JavaRuntimeVersion.JRE_21 to null
    }

    private fun parseJavaMajorVersion(rawVersion: String): Int? {
        val cleaned = rawVersion.substringBefore('+').substringBefore('-').trim()
        val parts = cleaned.split('.')
        val first = parts.getOrNull(0)?.toIntOrNull() ?: return null
        return if (first == 1) {
            parts.getOrNull(1)?.toIntOrNull() ?: 8
        } else {
            first
        }
    }

    /**
     * Decompresses all Pack200 archives (`.pack`) within `dir` into standard `.jar` files
     * using the bundled `libunpack200.so` in `nativeLibraryDir` (or system `unpack200`).
     */
    fun unpackPack200Files(dir: File) {
        val packFiles = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".pack") }.toList()
        if (packFiles.isEmpty()) return

        dir.setWritable(true, false)
        packFiles.forEach { it.setWritable(true, true) }

        val isAndroid = runCatching {
            Build.VERSION::class.java.getField("SDK_INT").getInt(null) > 0
        }.getOrDefault(false)

        val candidateUnpackers = buildList {
            nativeLibraryDir?.let { add(File(it, "libunpack200.so")) }
            if (!isAndroid) {
                add(File(dir, "bin/unpack200"))
                add(File(getRuntimeExecDir(JavaRuntimeVersion.JRE_8), "bin/unpack200"))
                add(File(getRuntimeStorageDir(JavaRuntimeVersion.JRE_8), "bin/unpack200"))
            }
        }
        val unpacker = candidateUnpackers.firstOrNull { it.isFile && it.canExecute() }
            ?: candidateUnpackers.firstOrNull { it.isFile }
            ?: findSystemUnpack200(isAndroid, dir)
            ?: throw IOException("No unpack200 binary found to unpack Java 8 (.pack files). nativeLibraryDir=${nativeLibraryDir?.absolutePath}")

        unpacker.setExecutable(true, false)

        for (packFile in packFiles) {
            val destJar = File(packFile.parentFile, packFile.name.removeSuffix(".pack"))
            destJar.parentFile?.mkdirs()
            destJar.delete()

            val pb = ProcessBuilder(
                unpacker.absolutePath,
                "-q",
                "-r",
                packFile.absolutePath,
                destJar.absolutePath
            )
            pb.directory(unpacker.parentFile ?: dir)
            nativeLibraryDir?.let {
                pb.environment()["LD_LIBRARY_PATH"] = it.absolutePath
            }
            val proc = pb.start()
            val exitCode = proc.waitFor()
            if (exitCode != 0) {
                val err = proc.errorStream.bufferedReader().readText()
                throw IOException("unpack200 failed on ${packFile.name} (exit $exitCode): $err")
            }
            if (packFile.exists()) {
                packFile.delete()
            }
        }
    }

    private fun findSystemUnpack200(isAndroid: Boolean, dir: File): File? {
        if (!isAndroid) {
            val localBin = File(dir, "bin/unpack200")
            if (localBin.isFile && localBin.canExecute()) return localBin
        }
        val path = System.getenv("PATH") ?: return null
        return path.split(File.pathSeparator)
            .map { File(it, "unpack200") }
            .firstOrNull { it.isFile && it.canExecute() }
    }

    private fun applyExecutablePermissions(homeDir: File) {
        listOf("bin", "jre/bin").forEach { relBin ->
            File(homeDir, relBin).listFiles()?.forEach { file ->
                if (file.isFile && (!file.canRead() || !file.canExecute() || file.canWrite())) {
                    file.setReadable(true, false)
                    file.setExecutable(true, false)
                    file.setWritable(false, false)
                }
            }
        }
        listOf("lib", "jre/lib").forEach { relLib ->
            val libRoot = File(homeDir, relLib)
            if (libRoot.isDirectory) {
                libRoot.walkTopDown().forEach { file ->
                    if (file.isFile &&
                        (file.name.endsWith(".so") || file.name.contains(".so.") || file.name == "jexec" || file.name == "jspawnhelper") &&
                        (!file.canRead() || !file.canExecute() || file.canWrite())
                    ) {
                        file.setReadable(true, false)
                        file.setExecutable(true, false)
                        file.setWritable(false, false)
                    }
                }
            }
        }
    }

    /**
     * Resolves and canonicalizes JRE native library directories in priority order (`jli`, `server`/`client`,
     * arch dirs, then root `lib`/`jre/lib`), keeping only directories that actually contain `.so` binaries so
     * symlinked/empty paths never slow down `dlopen` or bloat `java.library.path`.
     */
    internal fun resolveLibraryDirectories(homeDir: File, abi: RuntimeAbi): List<File> {
        val candidates = listOf(
            File(homeDir, "lib/jli"),
            File(homeDir, "lib/server"),
            File(homeDir, "lib/client"),
            File(homeDir, "lib/${abi.jre8ArchDir}/jli"),
            File(homeDir, "lib/${abi.jre8ArchDir}/server"),
            File(homeDir, "lib/${abi.jre8ArchDir}/client"),
            File(homeDir, "jre/lib/jli"),
            File(homeDir, "jre/lib/${abi.jre8ArchDir}/jli"),
            File(homeDir, "jre/lib/${abi.jre8ArchDir}/server"),
            File(homeDir, "jre/lib/${abi.jre8ArchDir}/client"),
            File(homeDir, "lib"),
            File(homeDir, "lib/${abi.jre8ArchDir}"),
            File(homeDir, "jre/lib"),
            File(homeDir, "jre/lib/${abi.jre8ArchDir}"),
        )
        return candidates
            .asSequence()
            .filter { dir ->
                dir.isDirectory && (dir.listFiles()?.any { f ->
                    f.isFile && (f.name.endsWith(".so") || f.name.contains(".so."))
                } == true)
            }
            .map { dir -> runCatching { dir.canonicalFile }.getOrElse { dir.absoluteFile } }
            .distinctBy { it.path }
            .toList()
    }

    private fun downloadString(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code from $url")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun downloadFileWithProgress(
        url: String,
        targetFile: File,
        onProgress: (fraction: Float, downloadedMb: Float, totalMb: Float, speedMbPerSec: Float) -> Unit
    ) {
        currentCoroutineContext().ensureActive()
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.part")
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code downloading $url")
            }
            val totalBytes = connection.contentLengthLong
            val startMs = System.currentTimeMillis()
            var lastEmitMs = 0L
            var downloadedBytes = 0L
            fun emitTransfer(force: Boolean = false) {
                if (totalBytes <= 0L) return
                val now = System.currentTimeMillis()
                if (!force && now - lastEmitMs < 50L) return
                lastEmitMs = now
                val fraction = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                val dlMb = downloadedBytes / (1024f * 1024f)
                val totalMb = (totalBytes / (1024f * 1024f)).coerceAtLeast(dlMb)
                val elapsedSec = ((now - startMs).coerceAtLeast(100L)) / 1000f
                val speed = (dlMb / elapsedSec).coerceAtLeast(0f)
                onProgress(fraction, dlMb, totalMb, speed)
            }
            connection.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        emitTransfer()
                    }
                }
            }
            emitTransfer(force = true)
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val DOMREI_RUNTIMES_BASE_URL =
            "https://raw.githubusercontent.com/STMCGaming/Domrei-Runtimes/main/runtimes"
        const val UNIVERSAL_ARCHIVE_NAME = "universal.tar.xz"
        private const val INSTALLED_MARKER_FILE = ".domrei_runtime_version"
        private const val USER_AGENT = "DomreiLauncher-GameEngine/1.0"

        /**
         * Selects the appropriate OpenJDK runtime version for a given Minecraft version
         * and optional Mojang JSON `javaVersion.majorVersion`.
         */
        fun selectRuntimeForMinecraft(
            mcVersion: String,
            requiredJavaMajor: Int? = null
        ): JavaRuntimeVersion {
            if (requiredJavaMajor != null && requiredJavaMajor > 0) {
                return JavaRuntimeVersion.fromMajor(requiredJavaMajor)
            }

            val trimmed = mcVersion.trim().lowercase()

            // Snapshots like "26w14a", "25w02a", "24w33a", "21w19a"
            val snapshotMatch = Regex("""^(\d{2})w(\d{2})[a-z]$""").find(trimmed)
            if (snapshotMatch != null) {
                val year = snapshotMatch.groupValues[1].toIntOrNull() ?: 0
                val week = snapshotMatch.groupValues[2].toIntOrNull() ?: 0
                return when {
                    year >= 26 -> JavaRuntimeVersion.JRE_25
                    year >= 24 || (year == 23 && week >= 51) -> JavaRuntimeVersion.JRE_21
                    year >= 21 -> JavaRuntimeVersion.JRE_17
                    else -> JavaRuntimeVersion.JRE_8
                }
            }

            // Legacy Beta / Alpha / Classic / Infdev / Pre-classic versions
            if (trimmed.startsWith("b1.") ||
                trimmed.startsWith("a1.") ||
                trimmed.startsWith("c0.") ||
                trimmed.startsWith("inf-") ||
                trimmed.startsWith("in-") ||
                trimmed.startsWith("rd-")
            ) {
                return JavaRuntimeVersion.JRE_8
            }

            // Standard semantic or year-based releases: e.g. "26.1", "1.21.4", "1.20.5", "1.18.2", "1.16.5"
            val numericParts = trimmed
                .substringBefore('-')
                .split('.')
                .mapNotNull { it.toIntOrNull() }

            if (numericParts.isNotEmpty()) {
                val first = numericParts[0]
                val second = numericParts.getOrElse(1) { 0 }
                val third = numericParts.getOrElse(2) { 0 }

                if (first >= 26) {
                    return JavaRuntimeVersion.JRE_25
                }
                if (first == 1) {
                    return when {
                        second >= 21 -> JavaRuntimeVersion.JRE_21
                        second == 20 && third >= 5 -> JavaRuntimeVersion.JRE_21
                        second >= 17 -> JavaRuntimeVersion.JRE_17
                        else -> JavaRuntimeVersion.JRE_8
                    }
                }
            }

            return JavaRuntimeVersion.JRE_21
        }

        /**
         * Resolves the target OpenJDK runtime according to whether automatic selection is enabled.
         */
        fun resolveTargetRuntime(
            mcVersion: String,
            requiredJavaMajor: Int? = null,
            autoSelectRuntime: Boolean = true,
            manualRuntime: JavaRuntimeVersion = JavaRuntimeVersion.JRE_21
        ): JavaRuntimeVersion {
            return if (autoSelectRuntime) {
                selectRuntimeForMinecraft(mcVersion = mcVersion, requiredJavaMajor = requiredJavaMajor)
            } else {
                manualRuntime
            }
        }
    }
}
