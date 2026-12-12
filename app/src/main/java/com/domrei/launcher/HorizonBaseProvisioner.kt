package com.domrei.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Makes sure the pinned Minecraft files Horizon's prepare imports are on disk, downloading only
 * what is missing. Horizon does not download the game ("play the pinned version once in your
 * launcher"), so when a Horizon instance is played before those files exist, the launcher fetches
 * them here from the *pinned* manifest (the client jar, the pinned libraries, the asset index and
 * the server jar), into the app's private `data/data` game folder [rootDir].
 *
 * The pinned manifest is bundled with Horizon's preparer root
 * (`<root>/.local/minecraft/<version>/manifest.json`); using it — not Mojang's current republish —
 * is what makes the imported files match Horizon's `research-lock.json`.
 */
internal object HorizonBaseProvisioner {
    /**
     * Makes sure the pinned version JSON exists before [ensure] reads it.
     *
     * The native client writes it on its first run, but that is after this pre-launch step: on a
     * fresh install [ensure] would see no manifest, skip, and the client would then fail on the
     * first library the launcher's own install lacks. Fetching it here (from the URL
     * `research-lock.json` pins, whose path carries the SHA-1) lets one launch provision
     * everything. No-op when the client already wrote it. [pins] are the version's pins bundled in
     * the app ([com.domrei.launcher.HorizonLauncher.horizonPins]).
     */
    suspend fun ensurePinnedManifest(
        root: File,
        pins: JSONObject,
        version: String,
        onProgress: (String) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val pinned = File(root, ".local/minecraft/$version/manifest.json")
            if (pinned.isFile && pinned.length() > 0L) return@runCatching pinned
            val lock = pins.getJSONObject("minecraft")
            val sha1 = lock.getString("manifest_sha1")
            val pinnedVersion = lock.optString("version").ifBlank { version }
            onProgress("Minecraft $pinnedVersion version file")
            download(
                "https://piston-meta.mojang.com/v1/packages/$sha1/$pinnedVersion.json",
                pinned,
            )
            require(matches(pinned, sha1)) { "pinned version file checksum mismatch" }
            pinned
        }
    }

    suspend fun ensure(
        rootDir: File,
        pinnedManifest: File,
        version: String,
        onProgress: (String, Float) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(pinnedManifest.isFile) { "missing ${pinnedManifest.path}" }
            val manifest = JSONObject(pinnedManifest.readText(Charsets.UTF_8))
            val downloads = manifest.optJSONObject("downloads") ?: JSONObject()
            val libraries = manifest.optJSONArray("libraries")

            // The asset index is small, and its object list supplies the denominator: fetch it
            // first so every later step can report a real fraction instead of 0.
            var assetIndexId: String? = null
            var assetHashes: List<String> = emptyList()
            manifest.optJSONObject("assetIndex")?.let { index ->
                val id = index.optString("id")
                val url = index.optString("url")
                if (id.isNotBlank() && url.isNotBlank()) {
                    val target = File(rootDir, "assets/indexes/$id.json")
                    if (!matches(target, index.optString("sha1"))) {
                        onProgress("asset index $id", 0.01f)
                        download(url, target)
                    }
                    assetIndexId = id
                    assetHashes = runCatching {
                        val objects = JSONObject(target.readText(Charsets.UTF_8))
                            .optJSONObject("objects") ?: return@runCatching emptyList()
                        objects.keys().asSequence()
                            .mapNotNull { name ->
                                objects.optJSONObject(name)?.optString("hash")
                                    ?.takeIf { it.isNotBlank() }
                            }
                            .toList()
                    }.getOrDefault(emptyList())
                }
            }

            val libraryArtifacts = (0 until (libraries?.length() ?: 0)).mapNotNull { index ->
                libraries?.optJSONObject(index)
                    ?.optJSONObject("downloads")
                    ?.optJSONObject("artifact")
                    ?.takeIf { !it.optString("path").isBlank() && !it.optString("url").isBlank() }
            }
            val client = downloads.optJSONObject("client")
            val server = downloads.optJSONObject("server")
            val total = (
                (if (client != null) 1 else 0) +
                    (if (server != null) 1 else 0) +
                    libraryArtifacts.size +
                    (if (assetIndexId != null) 1 else 0) +
                    assetHashes.size
                ).coerceAtLeast(1)
            var done = 0
            fun step(stage: String) {
                done += 1
                onProgress(stage, (done.toFloat() / total).coerceIn(0f, 1f))
            }

            client?.let { artifact ->
                val jar = File(rootDir, "versions/$version/$version.jar")
                if (!matches(jar, artifact.optString("sha1"))) {
                    download(artifact.optString("url"), jar)
                }
                step("Minecraft $version client")
            }

            server?.let { artifact ->
                val jar = File(rootDir, "horizon-server-$version.jar")
                if (!matches(jar, artifact.optString("sha1"))) {
                    download(artifact.optString("url"), jar)
                }
                step("Minecraft $version server")
            }

            for (artifact in libraryArtifacts) {
                val path = artifact.optString("path")
                val target = File(rootDir, "libraries/$path")
                if (!matches(target, artifact.optString("sha1"))) {
                    download(artifact.optString("url"), target)
                }
                step(path)
            }

            assetIndexId?.let { id -> step("asset index $id") }

            // The asset objects the index names: sounds, languages, built-in packs, the panorama.
            var assetDone = 0
            for (chunk in assetHashes.chunked(12)) {
                coroutineScope {
                    chunk.map { hash ->
                        async(Dispatchers.IO) {
                            val target = File(rootDir, "assets/objects/${hash.take(2)}/$hash")
                            if (!matches(target, hash)) {
                                // Best effort: one unreachable object must not abort the whole
                                // prepare; the preparer reports any it actually needed.
                                runCatching { download("$ASSET_BASE/${hash.take(2)}/$hash", target) }
                            }
                        }
                    }.awaitAll()
                }
                assetDone += chunk.size
                done += chunk.size
                onProgress(
                    "assets $assetDone/${assetHashes.size}",
                    (done.toFloat() / total).coerceIn(0f, 1f),
                )
            }
            onProgress("Minecraft $version files ready", 1f)
            Unit
        }
    }

    private const val ASSET_BASE = "https://resources.download.minecraft.net"

    /** Whether [file] exists and its SHA-1 equals [expected] (case-insensitive). */
    private fun matches(file: File, expected: String?): Boolean {
        if (!file.isFile || expected.isNullOrBlank()) return false
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
            .equals(expected, ignoreCase = true)
    }

    private fun download(url: String, target: File) {
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, target.name + ".part")
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
        }
        try {
            connection.inputStream.use { input ->
                partial.outputStream().use { output -> input.copyTo(output) }
            }
        } finally {
            connection.disconnect()
        }
        if (target.exists() && !target.delete()) {
            throw IllegalStateException("cannot replace ${target.path}")
        }
        if (!partial.renameTo(target)) {
            throw IllegalStateException("cannot move ${partial.path} to ${target.path}")
        }
    }
}