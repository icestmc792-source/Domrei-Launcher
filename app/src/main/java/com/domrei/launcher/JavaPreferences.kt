package com.domrei.launcher

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import com.domrei.gameengine.runtime.InstalledJavaRuntime
import com.domrei.gameengine.runtime.JavaRuntimeVersion
import com.domrei.gameengine.runtime.JdkManager
import com.domrei.gameengine.runtime.RuntimeAbi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Dynamic RAM allocation bounds computed from the device's physical memory and ABI
 * (following PojavLauncher's headroom and 32-bit/64-bit rules).
 */
data class MemoryAllocationBounds(
    val totalDeviceRamMb: Int,
    val minMemoryMb: Int,
    val maxMemoryMb: Int,
    val recommendedMemoryMb: Int,
    val stepMb: Int = JavaPreferences.MEMORY_STEP_MB,
    val is64Bit: Boolean = true,
)

/**
 * Persists Java Tweak settings in SharedPreferences across app restarts:
 * OpenJDK runtime selection, dynamic RAM allocation, custom JVM arguments,
 * and runtime archive import via Android storage URIs.
 */
class JavaPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun loadAutoSelectRuntime(): Boolean {
        return runCatching {
            prefs.getBoolean(KEY_AUTO_SELECT_RUNTIME, DEFAULT_AUTO_SELECT_RUNTIME)
        }.getOrDefault(DEFAULT_AUTO_SELECT_RUNTIME)
    }

    fun saveAutoSelectRuntime(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SELECT_RUNTIME, enabled).apply()
    }

    fun loadSelectedRuntime(): JavaRuntimeVersion {
        val storedDir = runCatching {
            prefs.getString(KEY_SELECTED_RUNTIME, DEFAULT_RUNTIME.dirName)
        }.getOrNull()
        return parseStoredRuntime(storedDir)
    }

    fun saveSelectedRuntime(runtime: JavaRuntimeVersion) {
        prefs.edit().putString(KEY_SELECTED_RUNTIME, runtime.dirName).apply()
    }

    fun loadMemoryBounds(abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi()): MemoryAllocationBounds {
        val totalRamMb = detectDeviceTotalRamMb(appContext)
        return computeMemoryBounds(
            totalDeviceRamMb = totalRamMb,
            is64Bit = is64BitAbi(abi),
        )
    }

    fun loadMemoryAllocationMb(bounds: MemoryAllocationBounds = loadMemoryBounds()): Int {
        val stored = runCatching { prefs.getInt(KEY_MEMORY_ALLOCATION_MB, -1) }.getOrDefault(-1)
        return if (stored < 0) {
            bounds.recommendedMemoryMb
        } else {
            snapMemoryMb(stored, bounds)
        }
    }

    fun saveMemoryAllocationMb(
        memoryMb: Int,
        bounds: MemoryAllocationBounds = loadMemoryBounds(),
    ): Int {
        val clamped = snapMemoryMb(memoryMb, bounds)
        prefs.edit().putInt(KEY_MEMORY_ALLOCATION_MB, clamped).apply()
        return clamped
    }

    fun loadCustomJvmArgs(): String {
        return runCatching {
            prefs.getString(KEY_CUSTOM_JVM_ARGS, "").orEmpty()
        }.getOrDefault("")
    }

    fun saveCustomJvmArgs(args: String) {
        prefs.edit().putString(KEY_CUSTOM_JVM_ARGS, args).apply()
    }

    fun resetCustomJvmArgs() {
        prefs.edit().remove(KEY_CUSTOM_JVM_ARGS).apply()
    }

    suspend fun importRuntimeUri(
        sourceUri: Uri,
        jdkManager: JdkManager,
        abi: RuntimeAbi = RuntimeAbi.detectDeviceAbi(),
    ): Result<InstalledJavaRuntime> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = appContext.contentResolver
            val displayName = resolver.queryDisplayName(sourceUri) ?: "imported-runtime.tar.xz"
            val safeName = displayName.replace('/', '_').replace('\\', '_')
            val cacheDir = File(jdkManager.runtimesDir, ".cache").apply { mkdirs() }
            val tempArchive = File(cacheDir, "import_${System.currentTimeMillis()}_$safeName")
            try {
                resolver.openInputStream(sourceUri)?.use { input ->
                    tempArchive.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                    }
                } ?: throw IOException("Unable to open selected file")
                jdkManager.importRuntimeArchive(
                    archiveFile = tempArchive,
                    archiveNameHint = displayName,
                    abi = abi,
                ).getOrThrow()
            } finally {
                tempArchive.delete()
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    companion object {
        private const val PREFS_NAME = "domrei_java_preferences"
        private const val KEY_AUTO_SELECT_RUNTIME = "auto_select_runtime"
        private const val KEY_SELECTED_RUNTIME = "selected_runtime"
        private const val KEY_MEMORY_ALLOCATION_MB = "memory_allocation_mb"
        private const val KEY_CUSTOM_JVM_ARGS = "custom_jvm_args"
        const val DEFAULT_AUTO_SELECT_RUNTIME = true
        val DEFAULT_RUNTIME = JavaRuntimeVersion.JRE_21

        const val MIN_MEMORY_MB = 256
        const val MEMORY_STEP_MB = 64
        const val BIT32_MAX_MEMORY_MB = 1024
        const val FALLBACK_DEVICE_RAM_MB = 4096

        /** Resolves a persisted runtime directory key back to a supported [JavaRuntimeVersion]. */
        fun parseStoredRuntime(dirName: String?): JavaRuntimeVersion {
            return JavaRuntimeVersion.fromDirName(dirName) ?: DEFAULT_RUNTIME
        }

        /**
         * Returns `null` when automatic selection is active so the engine picks the runtime
         * dynamically per Minecraft version, or [selectedRuntime] when manual selection is active.
         */
        fun resolvePreferredRuntime(
            autoSelectRuntime: Boolean,
            selectedRuntime: JavaRuntimeVersion,
        ): JavaRuntimeVersion? {
            return if (autoSelectRuntime) null else selectedRuntime
        }

        fun is64BitAbi(abi: RuntimeAbi): Boolean {
            return abi == RuntimeAbi.ARM64 || abi == RuntimeAbi.X86_64
        }

        /** Reads total physical device RAM in MiB via [ActivityManager.MemoryInfo], falling back to `/proc/meminfo`. */
        fun detectDeviceTotalRamMb(context: Context): Int {
            val fromActivityManager = runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(memInfo)
                (memInfo.totalMem / (1024L * 1024L)).toInt()
            }.getOrDefault(0)
            if (fromActivityManager > 0) return fromActivityManager

            val fromProcMeminfo = runCatching {
                val memTotalLine = File("/proc/meminfo").useLines { lines ->
                    lines.firstOrNull { it.startsWith("MemTotal:") }
                }
                val kb = memTotalLine
                    ?.removePrefix("MemTotal:")
                    ?.trim()
                    ?.split(Regex("""\s+"""))
                    ?.firstOrNull()
                    ?.toLongOrNull()
                    ?: 0L
                (kb / 1024L).toInt()
            }.getOrDefault(0)
            if (fromProcMeminfo > 0) return fromProcMeminfo

            return FALLBACK_DEVICE_RAM_MB
        }

        /**
         * Computes PojavLauncher-style min/max/recommended JVM heap allocation bounds from
         * the device's physical RAM and address space width (32-bit vs 64-bit).
         */
        fun computeMemoryBounds(
            totalDeviceRamMb: Int,
            is64Bit: Boolean = true,
        ): MemoryAllocationBounds {
            val safeTotal = totalDeviceRamMb.coerceAtLeast(512)
            val osReserveMb = if (safeTotal <= 2048) {
                maxOf(384, (safeTotal * 0.25f).roundToInt())
            } else {
                minOf(4096, maxOf(768, (safeTotal * 0.22f).roundToInt()))
            }
            val unalignedMax = (safeTotal - osReserveMb).coerceAtLeast(MIN_MEMORY_MB)
            val abiCappedMax = if (is64Bit) unalignedMax else minOf(unalignedMax, BIT32_MAX_MEMORY_MB)
            val minMb = MIN_MEMORY_MB.coerceAtMost(abiCappedMax)
            val alignedMax = ((abiCappedMax - minMb) / MEMORY_STEP_MB) * MEMORY_STEP_MB + minMb

            val baseRecommendation = when {
                !is64Bit || safeTotal <= 1536 -> 512
                safeTotal <= 2560 -> 768
                safeTotal <= 3584 -> 1024
                safeTotal <= 5120 -> 1536
                safeTotal <= 7168 -> 2048
                safeTotal <= 10240 -> 3072
                else -> 4096
            }
            val snappedRec = (((baseRecommendation - minMb).toFloat() / MEMORY_STEP_MB).roundToInt() * MEMORY_STEP_MB + minMb)
                .coerceIn(minMb, alignedMax)

            return MemoryAllocationBounds(
                totalDeviceRamMb = safeTotal,
                minMemoryMb = minMb,
                maxMemoryMb = alignedMax,
                recommendedMemoryMb = snappedRec,
                stepMb = MEMORY_STEP_MB,
                is64Bit = is64Bit,
            )
        }

        /** Snaps [rawMb] to [MemoryAllocationBounds.stepMb] inside `[minMemoryMb, maxMemoryMb]`. */
        fun snapMemoryMb(rawMb: Int, bounds: MemoryAllocationBounds): Int {
            val clamped = rawMb.coerceIn(bounds.minMemoryMb, bounds.maxMemoryMb)
            val step = bounds.stepMb.coerceAtLeast(1)
            val snapped = (((clamped - bounds.minMemoryMb).toFloat() / step).roundToInt() * step + bounds.minMemoryMb)
            return snapped.coerceIn(bounds.minMemoryMb, bounds.maxMemoryMb)
        }

        /** Ensures initial `-Xms` heap size never exceeds the allocated `-Xmx` limit. */
        fun resolveMinMemoryMb(maxMemoryMb: Int): Int {
            val safeMax = maxMemoryMb.coerceAtLeast(128)
            return minOf(512, safeMax).coerceAtLeast(minOf(256, safeMax))
        }

        /**
         * Splits a raw custom JVM arguments string on whitespace while preserving single-quoted
         * and double-quoted tokens and backslash escapes.
         */
        fun parseJvmArguments(rawArgs: String): List<String> {
            val result = mutableListOf<String>()
            val current = StringBuilder()
            var inSingleQuote = false
            var inDoubleQuote = false
            var escaping = false
            var hasToken = false

            for (ch in rawArgs) {
                when {
                    escaping -> {
                        current.append(ch)
                        escaping = false
                        hasToken = true
                    }
                    ch == '\\' && !inSingleQuote -> {
                        escaping = true
                        hasToken = true
                    }
                    ch == '\'' && !inDoubleQuote -> {
                        inSingleQuote = !inSingleQuote
                        hasToken = true
                    }
                    ch == '"' && !inSingleQuote -> {
                        inDoubleQuote = !inDoubleQuote
                        hasToken = true
                    }
                    ch.isWhitespace() && !inSingleQuote && !inDoubleQuote -> {
                        if (hasToken) {
                            result += current.toString()
                            current.clear()
                            hasToken = false
                        }
                    }
                    else -> {
                        current.append(ch)
                        hasToken = true
                    }
                }
            }
            if (escaping) {
                current.append('\\')
                hasToken = true
            }
            if (hasToken) {
                result += current.toString()
            }
            return result.filter { it.isNotEmpty() }
        }
    }
}
