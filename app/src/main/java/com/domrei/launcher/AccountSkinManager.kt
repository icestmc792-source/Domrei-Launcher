package com.domrei.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.domrei.skinview.DefaultSkin
import com.domrei.skinview.MojangSkinApi
import com.domrei.skinview.SkinUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

data class LocalSkinHistoryItem(
    val hash: String,
    val bitmap: Bitmap,
)

object AccountSkinManager {
    private const val TAG = "AccountSkinManager"
    private const val SKINS_DIR = "skins"
    private const val DEFAULT_SKIN_ASSET = "skin.png"
    private const val DEFAULT_CACHE_KEY = "__default__"

    // In-memory caches eliminate repeated disk I/O, PNG decoding, and head-crop work on tab switches.
    private val skinCache = ConcurrentHashMap<String, Bitmap>()
    private val capeCache = ConcurrentHashMap<String, Bitmap>()
    private val missingCapeKeys = ConcurrentHashMap.newKeySet<String>()
    private val headImageCache = ConcurrentHashMap<String, ImageBitmap>()
    private val pixelArtPaint by lazy {
        Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
        }
    }
    private val capeOptionCache = ConcurrentHashMap<String, Bitmap>()
    private val capeOptionPreviewCache = ConcurrentHashMap<String, ImageBitmap>()
    private const val MAX_PICKED_SKIN_FILE_BYTES = 4 * 1024 * 1024
    private const val MAX_MOJANG_SKIN_BYTES = 24 * 1024
    private const val MAX_LOCAL_SKIN_HISTORY = 12
    private const val HISTORY_INDEX_FILE = "history.json"

    /** Shared by every skin/cape path lookup; constructing a Regex per call is surprisingly costly. */
    private val UNSAFE_FILE_CHARS = Regex("[^a-zA-Z0-9_.-]")
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    /**
     * Pixel hashes are recomputed when the wardrobe opens to hide the currently equipped skin.
     * Cached textures are treated as immutable, so a weak identity map avoids re-hashing them on
     * every composition while still allowing bitmaps to be collected.
     */
    private val contentHashCache = Collections.synchronizedMap(WeakHashMap<Bitmap, String>())

    private fun sanitizeFileKey(key: String): String = key.replace(UNSAFE_FILE_CHARS, "_")

    @Volatile
    private var cachedDefaultSkin: Bitmap? = null
    @Volatile
    private var cachedNoAccountSkin: Bitmap? = null

    private fun cacheKey(account: LauncherAccount?): String {
        if (account == null) return DEFAULT_CACHE_KEY
        if (isMicrosoftAccount(account)) {
            val msAccount = account
            val uuid = msAccount.uuid?.trim()?.lowercase().orEmpty()
            return "ms:${msAccount.id}:$uuid"
        }
        return "local:${account.id}"
    }

    private fun skinStorageKeys(account: LauncherAccount): List<String> =
        if (isMicrosoftAccount(account)) getSkinCandidates(account) else listOf("offline_${account.id}")

    private fun invalidateSkinCache() {
        skinCache.clear()
        headImageCache.clear()
    }

    private fun invalidateSkinCacheForAccount(account: LauncherAccount) {
        val key = cacheKey(account)
        skinCache.remove(key)
        headImageCache.remove(key)
    }

    private fun invalidateCapeCache() {
        capeCache.clear()
        missingCapeKeys.clear()
    }

    private fun invalidateCapeCacheForAccount(account: LauncherAccount) {
        val key = cacheKey(account)
        capeCache.remove(key)
        missingCapeKeys.remove(key)
    }

    fun isMicrosoftAccount(account: LauncherAccount?): Boolean {
        return account != null &&
            account.typeRes == R.string.account_type_microsoft &&
            !account.uuid.isNullOrBlank()
    }

    fun getSkinsDirectory(context: Context): File {
        val dir = File(context.filesDir, SKINS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getSkinFile(context: Context, key: String): File {
        return File(getSkinsDirectory(context), "${sanitizeFileKey(key)}.png")
    }

    fun getSkinCandidates(account: LauncherAccount): List<String> {
        if (!isMicrosoftAccount(account)) return emptyList()
        val uuid = account.uuid?.trim().orEmpty()
        val cleanUuid = uuid.replace("-", "")
        return listOf(uuid, cleanUuid, account.id).distinct()
    }

    /** The account's saved skin PNG, if the wardrobe has one for it. */
    fun existingSkinFile(context: Context, account: LauncherAccount): File? =
        skinStorageKeys(account)
            .asSequence()
            .map { getSkinFile(context, it) }
            .firstOrNull { it.isFile && it.length() > 0 }

    /** The account's saved cape PNG, if the wardrobe has one for it. */
    fun existingCapeFile(context: Context, account: LauncherAccount): File? {
        if (!isMicrosoftAccount(account)) return null
        return getSkinCandidates(account)
            .asSequence()
            .map { getCapeFile(context, it) }
            .firstOrNull { it.isFile && it.length() > 0 }
    }

    fun hasSkin(context: Context, account: LauncherAccount): Boolean {
        return skinStorageKeys(account).any { key ->
            val file = getSkinFile(context, key)
            file.isFile && file.length() > 0
        }
    }

    fun saveSkinBitmap(context: Context, account: LauncherAccount, bitmap: Bitmap) {
        val normalized = SkinUtils.normalizeSkin(bitmap)
        if (!isMicrosoftAccount(account) && account.id.isNotBlank()) {
            val previousBitmap = if (hasSkin(context, account)) loadSkin(context, account) else loadDefaultSkin(context)
            val newHash = computeSkinContentHash(normalized)
            val prevHash = computeSkinContentHashCached(previousBitmap)
            if (prevHash != newHash && readLocalSkinHistoryOrder(context, account).isEmpty()) {
                recordLocalSkinHistoryEntry(context, account, previousBitmap, prevHash)
            }
            recordLocalSkinHistoryEntry(context, account, normalized, newHash)
        }
        val bytes = ByteArrayOutputStream().use { bos ->
            normalized.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }
        for (key in skinStorageKeys(account)) {
            runCatching {
                val file = getSkinFile(context, key)
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
            }
        }
        invalidateSkinCacheForAccount(account)
    }

    fun saveSkinBitmapForKey(context: Context, key: String, bitmap: Bitmap) {
        val normalized = SkinUtils.normalizeSkin(bitmap)
        val file = getSkinFile(context, key)
        file.parentFile?.mkdirs()
        runCatching {
            FileOutputStream(file).use { out ->
                normalized.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
        invalidateSkinCache()
    }

    fun deleteSkin(context: Context, account: LauncherAccount) {
        for (key in skinStorageKeys(account)) {
            runCatching {
                val file = getSkinFile(context, key)
                if (file.exists()) file.delete()
            }
        }
        if (account.id.isNotBlank()) {
            runCatching { getOfflineHistoryDirectory(context, account).deleteRecursively() }
        }
        invalidateSkinCacheForAccount(account)
    }

    private fun getOfflineHistoryDirectory(context: Context, account: LauncherAccount): File {
        return File(getSkinsDirectory(context), "history_${sanitizeFileKey(account.id)}")
    }

    fun computeSkinContentHash(bitmap: Bitmap): String {
        val normalized = SkinUtils.normalizeSkin(bitmap)
        val w = normalized.width
        val h = normalized.height
        val pixels = IntArray(w * h)
        normalized.getPixels(pixels, 0, w, 0, 0, w, h)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(byteArrayOf((w ushr 8).toByte(), w.toByte(), (h ushr 8).toByte(), h.toByte()))
        val rowBytes = ByteArray(w * 4)
        for (y in 0 until h) {
            val rowStart = y * w
            var idx = 0
            for (x in 0 until w) {
                val argb = pixels[rowStart + x]
                rowBytes[idx++] = (argb ushr 24).toByte()
                rowBytes[idx++] = (argb ushr 16).toByte()
                rowBytes[idx++] = (argb ushr 8).toByte()
                rowBytes[idx++] = argb.toByte()
            }
            digest.update(rowBytes)
        }
        val hashBytes = digest.digest()
        return buildString(hashBytes.size * 2) {
            for (byte in hashBytes) {
                val value = byte.toInt() and 0xFF
                append(HEX_DIGITS[value ushr 4])
                append(HEX_DIGITS[value and 0x0F])
            }
        }
    }

    /**
     * Memoized variant for already-loaded skin textures (ui previews/wardrobe). Callers must not
     * mutate the bitmap in place afterwards; loaded textures are treated as immutable elsewhere too.
     */
    fun computeSkinContentHashCached(bitmap: Bitmap): String {
        contentHashCache[bitmap]?.let { return it }
        val computed = computeSkinContentHash(bitmap)
        contentHashCache[bitmap] = computed
        return computed
    }

    private fun readLocalSkinHistoryOrder(context: Context, account: LauncherAccount): List<String> {
        val indexFile = File(getOfflineHistoryDirectory(context, account), HISTORY_INDEX_FILE)
        if (!indexFile.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(indexFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val h = arr.optString(i).trim()
                    if (h.isNotEmpty()) add(h)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun recordLocalSkinHistoryEntry(
        context: Context,
        account: LauncherAccount,
        normalizedBitmap: Bitmap,
        hash: String,
    ) {
        val historyDir = getOfflineHistoryDirectory(context, account)
        if (!historyDir.exists()) historyDir.mkdirs()
        val pngFile = File(historyDir, "$hash.png")
        if (!pngFile.isFile || pngFile.length() == 0L) {
            runCatching {
                FileOutputStream(pngFile).use { out ->
                    normalizedBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
        val existing = readLocalSkinHistoryOrder(context, account).filterNot { it == hash }
        val updated = (listOf(hash) + existing).take(MAX_LOCAL_SKIN_HISTORY)
        val pruned = (listOf(hash) + existing).drop(MAX_LOCAL_SKIN_HISTORY)
        pruned.forEach { oldHash ->
            runCatching { File(historyDir, "$oldHash.png").delete() }
        }
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        runCatching { File(historyDir, HISTORY_INDEX_FILE).writeText(arr.toString()) }
    }

    suspend fun loadOfflineSkinHistoryAsync(
        context: Context,
        account: LauncherAccount,
    ): List<LocalSkinHistoryItem> = withContext(Dispatchers.IO) {
        if (isMicrosoftAccount(account) || account.id.isBlank()) return@withContext emptyList()
        val currentHash = computeSkinContentHashCached(loadSkin(context, account))
        val historyDir = getOfflineHistoryDirectory(context, account)
        val order = readLocalSkinHistoryOrder(context, account)
        buildList {
            for (hash in order) {
                if (hash == currentHash) continue
                val file = File(historyDir, "$hash.png")
                if (!file.isFile || file.length() == 0L) continue
                val loaded = runCatching {
                    file.inputStream().use { stream ->
                        SkinUtils.normalizeSkin(SkinUtils.fromStream(stream))
                    }
                }.getOrNull() ?: continue
                add(LocalSkinHistoryItem(hash = hash, bitmap = loaded))
            }
        }
    }

    fun getCapeFile(context: Context, key: String): File {
        return File(getSkinsDirectory(context), "${sanitizeFileKey(key)}_cape.png")
    }

    fun getCapeCheckedFile(context: Context, key: String): File {
        return File(getSkinsDirectory(context), "${sanitizeFileKey(key)}_cape.checked")
    }

    fun hasCapeChecked(context: Context, account: LauncherAccount): Boolean {
        if (!isMicrosoftAccount(account)) return true
        return getSkinCandidates(account).any { key ->
            val capeFile = getCapeFile(context, key)
            val checkedFile = getCapeCheckedFile(context, key)
            (capeFile.isFile && capeFile.length() > 0) || checkedFile.exists()
        }
    }

    fun markCapeCheckedForKey(context: Context, key: String) {
        runCatching {
            val file = getCapeCheckedFile(context, key)
            file.parentFile?.mkdirs()
            if (!file.exists()) file.createNewFile()
        }
    }

    fun saveCapeBitmap(context: Context, account: LauncherAccount, bitmap: Bitmap) {
        if (!isMicrosoftAccount(account)) return
        val normalized = SkinUtils.normalizeCape(bitmap)
        val bytes = ByteArrayOutputStream().use { bos ->
            normalized.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }
        for (key in getSkinCandidates(account)) {
            runCatching {
                val file = getCapeFile(context, key)
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
                markCapeCheckedForKey(context, key)
            }
        }
        invalidateCapeCacheForAccount(account)
    }

    fun saveCapeBitmapForKey(context: Context, key: String, bitmap: Bitmap) {
        val normalized = SkinUtils.normalizeCape(bitmap)
        val file = getCapeFile(context, key)
        file.parentFile?.mkdirs()
        runCatching {
            FileOutputStream(file).use { out ->
                normalized.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            markCapeCheckedForKey(context, key)
        }
        invalidateCapeCache()
    }

    fun deleteCape(context: Context, account: LauncherAccount, markChecked: Boolean = true) {
        for (key in getSkinCandidates(account)) {
            runCatching {
                val file = getCapeFile(context, key)
                if (file.exists()) file.delete()
                if (markChecked) {
                    markCapeCheckedForKey(context, key)
                } else {
                    val checkedFile = getCapeCheckedFile(context, key)
                    if (checkedFile.exists()) checkedFile.delete()
                }
            }
        }
        invalidateCapeCacheForAccount(account)
    }

    suspend fun downloadAndSaveCape(context: Context, key: String, url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val secureUrl = if (url.startsWith("http://", ignoreCase = true)) {
                url.replaceFirst("http://", "https://", ignoreCase = true)
            } else {
                url
            }
            val raw = SkinUtils.fromUrl(secureUrl)
            val normalized = SkinUtils.normalizeCape(raw)
            saveCapeBitmapForKey(context, key, normalized)
            normalized
        }.onFailure { Log.w(TAG, "Failed to download and save cape for $key from $url", it) }
            .getOrNull()
    }

    suspend fun downloadAndSaveSkin(context: Context, key: String, url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val secureUrl = if (url.startsWith("http://", ignoreCase = true)) {
                url.replaceFirst("http://", "https://", ignoreCase = true)
            } else {
                url
            }
            val raw = SkinUtils.fromUrl(secureUrl)
            val normalized = SkinUtils.normalizeSkin(raw)
            saveSkinBitmapForKey(context, key, normalized)
            normalized
        }.onFailure { Log.w(TAG, "Failed to download and save skin for $key from $url", it) }
            .getOrNull()
    }

    /**
     * Dynamic skin syncing is viable ONLY for Microsoft accounts using the official Minecraft API and UUID.
     * Offline accounts always use the default Minecraft skin.
     */
    suspend fun syncAccountSkin(
        context: Context,
        account: LauncherAccount,
        force: Boolean = false,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!isMicrosoftAccount(account)) {
            return@withContext null
        }

        if (!force && hasSkin(context, account) && hasCapeChecked(context, account)) {
            return@withContext loadSkin(context, account)
        }

        val uuid = account.uuid?.trim().orEmpty()
        val cleanUuid = uuid.replace("-", "")
        if (cleanUuid.length != 32) {
            Log.w(TAG, "Cannot sync skin: Invalid Minecraft UUID length '${account.uuid}'")
            return@withContext null
        }

        var downloaded: Bitmap? = null
        var downloadedCape: Bitmap? = null

        // 1. Fetch official skin & cape by UUID from Mojang API
        val mojangRes = MojangSkinApi.fetchByUuid(cleanUuid)
        val profile = mojangRes.getOrNull()
        if (profile?.skinBitmap != null) {
            downloaded = profile.skinBitmap
        } else if (!profile?.skinUrl.isNullOrEmpty()) {
            downloaded = runCatching { SkinUtils.fromUrl(profile!!.skinUrl!!) }.getOrNull()
        }

        if (profile?.capeBitmap != null) {
            downloadedCape = profile.capeBitmap
        } else if (!profile?.capeUrl.isNullOrEmpty()) {
            downloadedCape = runCatching { SkinUtils.fromUrl(profile!!.capeUrl!!) }.getOrNull()
        }

        // 2. Fallback: Crafatar CDN by official UUID (resilient to Mojang session server 429 rate limits)
        if (downloaded == null) {
            downloaded = runCatching {
                SkinUtils.fromUrl("https://crafatar.com/skins/$cleanUuid")
            }.getOrNull()
        }

        if (downloadedCape == null && profile?.capeUrl != null) {
            downloadedCape = runCatching {
                SkinUtils.fromUrl("https://crafatar.com/capes/$cleanUuid")
            }.getOrNull()
        }

        if (downloadedCape != null) {
            saveCapeBitmap(context, account, downloadedCape)
        } else if (profile != null && profile.capeUrl == null) {
            deleteCape(context, account)
        }

        if (downloaded != null) {
            val normalized = SkinUtils.normalizeSkin(downloaded)
            saveSkinBitmap(context, account, normalized)
            return@withContext normalized
        }

        null
    }

    /**
     * Loads the cape bitmap for [account].
     * ONLY Microsoft accounts with an official equipped cape return a cape.
     * Default/offline accounts and accounts without an equipped cape return null (no cape).
     */
    fun loadCape(context: Context, account: LauncherAccount?): Bitmap? {
        if (!isMicrosoftAccount(account)) return null
        val key = cacheKey(account)
        capeCache[key]?.let { return it }
        if (missingCapeKeys.contains(key)) return null
        for (candidate in getSkinCandidates(account!!)) {
            val file = getCapeFile(context, candidate)
            if (file.isFile && file.length() > 0) {
                val loaded = runCatching {
                    file.inputStream().use { stream ->
                        val raw = SkinUtils.fromStream(stream)
                        SkinUtils.normalizeCape(raw)
                    }
                }.getOrNull()
                if (loaded != null) {
                    capeCache[key] = loaded
                    return loaded
                }
            }
        }
        missingCapeKeys.add(key)
        return null
    }

    /** Returns the classic normalized default skin, cached in memory after first load. */
    fun loadDefaultSkin(context: Context): Bitmap {
        cachedDefaultSkin?.let { return it }
        val loaded = runCatching { SkinUtils.fromAsset(context, DEFAULT_SKIN_ASSET) }
            .mapCatching { SkinUtils.normalizeSkin(it) }
            .getOrElse { DefaultSkin.create(slim = false) }
            .let { SkinUtils.toClassicModel(it) }
        cachedDefaultSkin = loaded
        return loaded
    }

    /** Returns the desaturated classic placeholder skin used when no account is selected. */
    fun loadNoAccountSkin(context: Context): Bitmap {
        cachedNoAccountSkin?.let { return it }
        val loaded = runCatching {
            val base = cachedDefaultSkin ?: SkinUtils.toClassicModel(
                SkinUtils.normalizeSkin(SkinUtils.fromAsset(context, DEFAULT_SKIN_ASSET)),
            )
            SkinUtils.toGrayscale(base)
        }
            .onFailure { Log.w(TAG, "No usable $DEFAULT_SKIN_ASSET, using gray placeholder", it) }
            .getOrElse { DefaultSkin.createPlaceholder() }
        cachedNoAccountSkin = loaded
        return loaded
    }

    /** Extracts the 8x8 front head face (8, 8) + hat overlay (40, 8) as an [ImageBitmap]. */
    fun extractSkinHead(skinBitmap: Bitmap): ImageBitmap {
        val scale = (skinBitmap.width / 64).coerceAtLeast(1)
        val headSize = 8 * scale
        val output = Bitmap.createBitmap(headSize, headSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val dst = Rect(0, 0, headSize, headSize)
        val faceSrc = Rect(8 * scale, 8 * scale, 16 * scale, 16 * scale)
        canvas.drawBitmap(skinBitmap, faceSrc, dst, pixelArtPaint)

        if (skinBitmap.width >= 48 * scale && skinBitmap.height >= 16 * scale) {
            val hatSrc = Rect(40 * scale, 8 * scale, 48 * scale, 16 * scale)
            canvas.drawBitmap(skinBitmap, hatSrc, dst, pixelArtPaint)
        }
        return output.asImageBitmap()
    }

    /**
     * Loads the skin bitmap for [account], supporting both Microsoft official skins and custom
     * uploaded offline skins, falling back to the bundled default skin when none is cached.
     */
    fun loadSkin(context: Context, account: LauncherAccount?): Bitmap {
        val key = cacheKey(account)
        skinCache[key]?.let { return it }
        if (account != null) {
            for (candidate in skinStorageKeys(account)) {
                val file = getSkinFile(context, candidate)
                if (file.isFile && file.length() > 0) {
                    val loaded = runCatching {
                        file.inputStream().use { stream ->
                            val raw = SkinUtils.fromStream(stream)
                            SkinUtils.normalizeSkin(raw)
                        }
                    }.getOrNull()
                    if (loaded != null) {
                        skinCache[key] = loaded
                        return loaded
                    }
                }
            }
        }
        val fallback = loadDefaultSkin(context)
        skinCache[key] = fallback
        return fallback
    }

    fun loadSkinHead(context: Context, account: LauncherAccount?): ImageBitmap {
        val key = cacheKey(account)
        headImageCache[key]?.let { return it }
        val head = extractSkinHead(loadSkin(context, account))
        headImageCache[key] = head
        return head
    }

    fun getCachedSkin(account: LauncherAccount?): Bitmap? = skinCache[cacheKey(account)] ?: cachedDefaultSkin

    fun getCachedNoAccountSkin(): Bitmap? = cachedNoAccountSkin

    fun getCachedCape(account: LauncherAccount?): Bitmap? {
        if (!isMicrosoftAccount(account)) return null
        return capeCache[cacheKey(account)]
    }

    fun getCachedSkinHead(account: LauncherAccount?): ImageBitmap? {
        val key = cacheKey(account)
        return headImageCache[key] ?: headImageCache[DEFAULT_CACHE_KEY]
    }

    suspend fun loadSkinAsync(context: Context, account: LauncherAccount?): Bitmap =
        withContext(Dispatchers.IO) { loadSkin(context, account) }

    suspend fun loadNoAccountSkinAsync(context: Context): Bitmap =
        withContext(Dispatchers.IO) { loadNoAccountSkin(context) }

    suspend fun loadCapeAsync(context: Context, account: LauncherAccount?): Bitmap? =
        withContext(Dispatchers.IO) { loadCape(context, account) }

    suspend fun loadSkinHeadAsync(context: Context, account: LauncherAccount?): ImageBitmap =
        withContext(Dispatchers.IO) { loadSkinHead(context, account) }

    /** Pre-decodes default assets and every account's skin/cape/head off the UI thread. */
    suspend fun preloadAll(context: Context, accounts: List<LauncherAccount>) = withContext(Dispatchers.IO) {
        val defaultSkin = loadDefaultSkin(context)
        headImageCache.putIfAbsent(DEFAULT_CACHE_KEY, extractSkinHead(defaultSkin))
        loadNoAccountSkin(context)
        accounts.forEach { account ->
            val skin = loadSkin(context, account)
            val key = cacheKey(account)
            headImageCache.putIfAbsent(key, extractSkinHead(skin))
            loadCape(context, account)
        }
    }

    /** Crops the crisp `10x16` front cape face (`(1,1)..(11,17)`) from a normalized cape texture. */
    fun extractCapePreview(capeBitmap: Bitmap): ImageBitmap {
        val normalized = SkinUtils.normalizeCape(capeBitmap)
        val scale = (normalized.width / 64).coerceAtLeast(1)
        val dstW = 10 * scale
        val dstH = 16 * scale
        val output = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawBitmap(
            normalized,
            Rect(1 * scale, 1 * scale, 11 * scale, 17 * scale),
            Rect(0, 0, dstW, dstH),
            pixelArtPaint,
        )
        return output.asImageBitmap()
    }

    /** Downloads (or reads from memory cache) an owned Mojang cape texture and its front preview. */
    suspend fun loadCapeOptionAsync(capeUrl: String): Pair<Bitmap, ImageBitmap>? = withContext(Dispatchers.IO) {
        val cachedBmp = capeOptionCache[capeUrl]
        val cachedPreview = capeOptionPreviewCache[capeUrl]
        if (cachedBmp != null && cachedPreview != null) {
            return@withContext cachedBmp to cachedPreview
        }
        val normalized = runCatching {
            SkinUtils.normalizeCape(SkinUtils.fromUrl(capeUrl))
        }.getOrNull() ?: return@withContext null
        val preview = extractCapePreview(normalized)
        capeOptionCache[capeUrl] = normalized
        capeOptionPreviewCache[capeUrl] = preview
        normalized to preview
    }

    /** Encodes a normalized `64x64` skin bitmap as PNG bytes suitable for Mojang's upload endpoint. */
    fun encodeSkinToPngBytes(skinBitmap: Bitmap): ByteArray {
        val normalized = SkinUtils.normalizeSkin(skinBitmap)
        val target = if (normalized.width == 64 && normalized.height == 64) {
            normalized
        } else {
            Bitmap.createScaledBitmap(normalized, 64, 64, false)
        }
        return ByteArrayOutputStream().use { bos ->
            target.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }
    }

    /**
     * Loads the account's real skin texture (never the bundled placeholder) as Mojang-ready PNG bytes
     * so switching skin model variant (`classic`/`slim`) can upload cleanly via multipart `/skins`.
     */
    suspend fun loadSkinPngBytesForVariantSwitch(
        context: Context,
        account: LauncherAccount,
        skinUrl: String?,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val bitmap = when {
            hasSkin(context, account) -> loadSkin(context, account)
            !skinUrl.isNullOrBlank() -> {
                val downloaded = runCatching { SkinUtils.fromUrl(skinUrl) }.getOrNull()
                downloaded?.let { SkinUtils.normalizeSkin(it) }?.also {
                    saveSkinBitmap(context, account, it)
                }
            }
            else -> null
        }
        bitmap?.let(::encodeSkinToPngBytes)
    }

    /** Reads, validates (`64x64` or `64x32`), normalizes, and encodes a picked skin file for Mojang upload. */
    fun readSkinPngForMojangUpload(context: Context, uri: Uri): ByteArray {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8192)
            val bos = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                require(total <= MAX_PICKED_SKIN_FILE_BYTES) {
                    context.getString(R.string.wardrobe_invalid_skin_size)
                }
                bos.write(buffer, 0, read)
            }
            bos.toByteArray()
        } ?: throw IllegalArgumentException(context.getString(R.string.wardrobe_invalid_skin_size))

        val decodeOpts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: throw IllegalArgumentException(context.getString(R.string.wardrobe_invalid_skin_size))
        require(decoded.width == 64 && (decoded.height == 64 || decoded.height == 32)) {
            context.getString(R.string.wardrobe_invalid_skin_size)
        }

        val pngBytes = encodeSkinToPngBytes(decoded)
        require(pngBytes.size <= MAX_MOJANG_SKIN_BYTES) {
            context.getString(R.string.wardrobe_invalid_skin_size)
        }
        return pngBytes
    }
}
